package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.ResultCode;
import com.wms_warehouse.entity.WmsInventory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V5.3 作业补缺与审批挂载：调拨申请/审批、货主调拨、补货任务、下架任务、库位整理、拣货合并、
 * PDA 盲收/退货/补货、异常升级、字段级审计查询、差错率统计、仓库数据授权。
 *
 * <p>数据源约定（同 V5.2）：本服务**不加 @DS、不加 @Transactional**——新表在主库 wms_warehouse；
 * 库存写入一律经 {@link InventoryCoreService} 的 @DS("inv") 独立事务；读库存用 {@code wms_inventory.wms_inventory} 显式 schema。
 *
 * <p>库存守恒：补货/下架/整理都是「同一单据一出一进」，减源库位（TYPE_OUT）+ 增目标库位（TYPE_IN）；
 * 货主调拨是「调出货主减 + 调入货主增」，流水成对出现。执行前先用条件 UPDATE 占位到 DONE，库存异常时回滚状态为 CREATED。
 */
@Service
public class V53OpsService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final List<String> APPLY_STATUSES = List.of("CREATED", "SUBMITTED", "APPROVED", "REJECTED", "CANCELLED");
    private static final List<String> TASK_STATUSES = List.of("CREATED", "DONE", "CANCELLED");
    private static final List<String> CLEAN_TYPES = List.of("RELOCATE", "MERGE");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private InventoryCoreService inventoryCoreService;
    @Autowired
    private WmsIdempotentService idempotentService;
    @Autowired
    private V41TransferService v41TransferService;
    @Autowired
    private V51ReturnService v51ReturnService;

    // ==================== F-00 meta ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("applyStatuses", APPLY_STATUSES);
        enums.put("taskStatuses", TASK_STATUSES);
        enums.put("cleanTypes", CLEAN_TYPES);
        enums.put("cleanStatuses", List.of("CREATED", "CONFIRMED", "CANCELLED"));
        enums.put("mergeStatuses", List.of("OPEN", "DONE", "CANCELLED"));
        enums.put("auditStatuses", List.of("APPROVED", "PENDING", "REJECTED"));
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) {
            owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        }
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) {
            warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        }
        out.put("warehouses", warehouses);
        out.put("skus", rows("SELECT id, sku_code, sku_name, barcode FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("locations", rows("SELECT id, location_code, warehouse_id FROM wms_location WHERE deleted = 0 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        return out;
    }

    // ==================== F-02 / F-03 调拨申请与审批 ====================

    public Map<String, Object> applyCreate(Map<String, Object> body) {
        Long ownerId = lng(body, "ownerId");
        Long fromWh = lng(body, "fromWarehouseId");
        Long toWh = lng(body, "toWarehouseId");
        Long fromLoc = lng(body, "fromLocationId");
        Long toLoc = lng(body, "toLocationId");
        Long skuId = lng(body, "skuId");
        BigDecimal qty = dec(body, "qty");
        if (ownerId == null || fromWh == null || toWh == null || fromLoc == null || toLoc == null || skuId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/fromWarehouseId/toWarehouseId/fromLocationId/toLocationId/skuId 必填");
        }
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(fromWh);
        warehouseScopeGuard.assertWriteWarehouse(toWh);
        if (fromWh.equals(toWh)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨申请要求调出仓与调入仓不同");
        }
        requireLocationInWarehouse(fromLoc, fromWh, "调出库位");
        requireLocationInWarehouse(toLoc, toWh, "调入库位");
        if (count("SELECT COUNT(*) FROM wms_sku WHERE id = ? AND deleted = 0", skuId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
        }
        String batchNo = str(body, "batchNo");
        String reason = str(body, "reason");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "TRANSFER_APPLY_CREATE", () -> {
            long id = IdWorker.getId();
            String applyNo = "TA" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            jdbcTemplate.update("""
                    INSERT INTO wms_transfer_apply
                        (id, apply_no, owner_id, from_warehouse_id, to_warehouse_id, from_location_id, to_location_id,
                         sku_id, batch_no, qty, reason, status, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, ?, NOW(), ?, NOW(), 0)
                    """, id, applyNo, ownerId, fromWh, toWh, fromLoc, toLoc, skuId,
                    batchNo == null ? "" : batchNo, qty, reason, trimToNull(reqId), operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("applyNo", applyNo);
            r.put("status", "CREATED");
            r.put("qty", plain(qty));
            return r;
        });
    }

    public Map<String, Object> applySubmit(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "TRANSFER_APPLY_SUBMIT", () -> {
            Map<String, Object> a = requireApply(id);
            ownerScopeGuard.assertOwnerAllowed(toLong(a.get("owner_id")));
            transition("wms_transfer_apply", id, "CREATED", "SUBMITTED", null);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("applyNo", a.get("apply_no"));
            r.put("status", "SUBMITTED");
            return r;
        });
    }

    public Map<String, Object> applyCancel(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        String reqId = str(body, "requestId");
        String reason = str(body, "reason");
        return idempotent(reqId, "TRANSFER_APPLY_CANCEL", () -> {
            Map<String, Object> a = requireApply(id);
            ownerScopeGuard.assertOwnerAllowed(toLong(a.get("owner_id")));
            int n = update("UPDATE wms_transfer_apply SET status = 'CANCELLED', approve_remark = ?, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0 AND status IN ('CREATED','SUBMITTED')", reason, operator(), id);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + a.get("status"));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("applyNo", a.get("apply_no"));
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> applyApprove(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        boolean approved = boolOf(body.get("approved"));
        String remark = str(body, "remark");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "TRANSFER_APPLY_APPROVE", () -> {
            Map<String, Object> a = requireApply(id);
            ownerScopeGuard.assertOwnerAllowed(toLong(a.get("owner_id")));
            String status = String.valueOf(a.get("status"));
            if (!"SUBMITTED".equals(status)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许审批：" + status);
            }
            String applyNo = String.valueOf(a.get("apply_no"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("applyNo", applyNo);
            if (approved) {
                // 审批通过：调 V4.1 调拨内核建单 + 审核，把「申请」与「执行」串起来
                Map<String, Object> cb = new LinkedHashMap<>();
                cb.put("ownerId", a.get("owner_id"));
                cb.put("fromWarehouseId", a.get("from_warehouse_id"));
                cb.put("toWarehouseId", a.get("to_warehouse_id"));
                cb.put("fromLocationId", a.get("from_location_id"));
                cb.put("toLocationId", a.get("to_location_id"));
                cb.put("skuId", a.get("sku_id"));
                cb.put("batchNo", a.get("batch_no"));
                cb.put("planQty", a.get("qty"));
                cb.put("applyReason", a.get("reason"));
                cb.put("remark", "V5.3 调拨申请 " + applyNo);
                Map<String, Object> created = v41TransferService.create(cb);
                Long tid = toLong(created.get("id"));
                String transferNo = String.valueOf(created.get("transferNo"));
                v41TransferService.approve(new LinkedHashMap<>(Map.of("id", String.valueOf(tid))));
                int n = update("UPDATE wms_transfer_apply SET status = 'APPROVED', transfer_id = ?, transfer_no = ?, "
                                + "approve_by = ?, approve_at = NOW(), approve_remark = ?, update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND status = 'SUBMITTED'",
                        tid, transferNo, operator(), remark, operator(), id);
                if (n != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "调拨申请状态已变化，请刷新后重试");
                }
                r.put("status", "APPROVED");
                r.put("transferId", String.valueOf(tid));
                r.put("transferNo", transferNo);
            } else {
                int n = update("UPDATE wms_transfer_apply SET status = 'REJECTED', approve_by = ?, approve_at = NOW(), "
                                + "approve_remark = ?, update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND status = 'SUBMITTED'",
                        operator(), remark, operator(), id);
                if (n != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "调拨申请状态已变化，请刷新后重试");
                }
                r.put("status", "REJECTED");
            }
            return r;
        });
    }

    public Map<String, Object> applyPage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE a.deleted = 0 ");
        String applyNo = str(body, "applyNo");
        if (StringUtils.hasText(applyNo)) {
            where.append(" AND a.apply_no LIKE ? ");
            args.add("%" + applyNo + "%");
        }
        String status = str(body, "status");
        if (StringUtils.hasText(status)) {
            where.append(" AND a.status = ? ");
            args.add(status);
        }
        appendOwnerScope(where, args, "a.owner_id", lng(body, "ownerId"), false);
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND (a.from_warehouse_id = ? OR a.to_warehouse_id = ?) ");
            args.add(wh);
            args.add(wh);
        } else {
            appendWarehouseScope(where, args, "a.from_warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_transfer_apply a" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT a.*, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = a.from_warehouse_id) from_warehouse_name, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = a.to_warehouse_id) to_warehouse_name, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = a.sku_id) sku_code, "
                + "(SELECT owner_name FROM wms_owner o WHERE o.id = a.owner_id) owner_name "
                + "FROM wms_transfer_apply a" + where + " ORDER BY a.id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    public Map<String, Object> applyDetail(Long id) {
        Map<String, Object> a = requireApply(id);
        ownerScopeGuard.assertQueryAllowed(toLong(a.get("owner_id")));
        warehouseScopeGuard.assertQueryWarehouse(toLong(a.get("from_warehouse_id")));
        Map<String, Object> out = new LinkedHashMap<>();
        // 复用 rows() 的 camel + id 字符串化口径
        List<Map<String, Object>> list = rows("SELECT a.*, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = a.from_warehouse_id) from_warehouse_name, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = a.to_warehouse_id) to_warehouse_name, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = a.sku_id) sku_code "
                + "FROM wms_transfer_apply a WHERE a.id = ?", id);
        if (!list.isEmpty()) out.putAll(list.get(0));
        return out;
    }

    // ==================== F-04 货主调拨 ====================

    public Map<String, Object> ownerTransferCreate(Map<String, Object> body) {
        Long wh = lng(body, "warehouseId");
        Long loc = lng(body, "locationId");
        Long skuId = lng(body, "skuId");
        BigDecimal qty = dec(body, "qty");
        Long ownerId = lng(body, "ownerId");
        Long toOwnerId = lng(body, "toOwnerId");
        if (wh == null || loc == null || skuId == null || ownerId == null || toOwnerId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/locationId/skuId/ownerId/toOwnerId 必填");
        }
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        }
        if (ownerId.equals(toOwnerId)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调出货主与调入货主不能相同");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        ownerScopeGuard.assertOwnerAllowed(toOwnerId);
        warehouseScopeGuard.assertWriteWarehouse(wh);
        requireLocationInWarehouse(loc, wh, "库位");
        if (count("SELECT COUNT(*) FROM wms_owner WHERE id = ? AND deleted = 0", toOwnerId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "调入货主不存在：" + toOwnerId);
        }
        String batchNo = str(body, "batchNo");
        String batch = batchNo == null ? "" : batchNo;
        String reqId = str(body, "requestId");
        return idempotent(reqId, "OWNER_TRANSFER_CREATE", () -> {
            Map<String, Object> inv = one("SELECT id, qty_on_hand, qty_locked FROM wms_inventory.wms_inventory "
                    + "WHERE warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ? AND batch_no = ? AND deleted = 0 LIMIT 1",
                    wh, ownerId, skuId, loc, batch);
            if (inv == null) {
                throw new BusinessException(BizCode.FIELD_READONLY, "调出货主在该库位没有库存，无法调拨");
            }
            BigDecimal avail = toDec(inv.get("qty_on_hand")).subtract(toDec(inv.get("qty_locked")));
            if (avail.compareTo(qty) < 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "调出货主可用库存不足（可用 " + plain(avail) + "）");
            }
            long id = IdWorker.getId();
            String transferNo = "OT" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            jdbcTemplate.update("""
                    INSERT INTO wms_owner_transfer
                        (id, transfer_no, warehouse_id, owner_id, to_owner_id, sku_id, batch_no, location_id, qty, status,
                         request_id, remark, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, transferNo, wh, ownerId, toOwnerId, skuId, batch, loc, qty,
                    trimToNull(reqId), str(body, "remark"), operator(), operator());

            Long fromInvId = toLong(inv.get("id"));
            inventoryCoreService.decreaseOnHand(fromInvId, qty, "OWNER_TRANSFER_OUT", transferNo,
                    "货主调拨转出 → 货主 " + toOwnerId);
            InventoryKey toKey = new InventoryKey(wh, toOwnerId, skuId, loc, batch, null, null);
            WmsInventory toInv = inventoryCoreService.increaseOnHand(toKey, qty, "OWNER_TRANSFER_IN", transferNo,
                    "货主调拨转入 ← 货主 " + ownerId);
            int n = update("UPDATE wms_owner_transfer SET status = 'DONE', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", operator(), id);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "货主调拨单状态已变化，请刷新后重试");
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("transferNo", transferNo);
            r.put("status", "DONE");
            r.put("qty", plain(qty));
            r.put("fromInventoryId", String.valueOf(fromInvId));
            r.put("toInventoryId", String.valueOf(toInv.getId()));
            return r;
        });
    }

    public Map<String, Object> ownerTransferPage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE t.deleted = 0 ");
        String no = str(body, "transferNo");
        if (StringUtils.hasText(no)) {
            where.append(" AND t.transfer_no LIKE ? ");
            args.add("%" + no + "%");
        }
        appendOwnerScope(where, args, "t.owner_id", lng(body, "ownerId"), false);
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND t.warehouse_id = ? ");
            args.add(wh);
        } else {
            appendWarehouseScope(where, args, "t.warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_owner_transfer t" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT t.*, "
                + "(SELECT owner_name FROM wms_owner o WHERE o.id = t.owner_id) owner_name, "
                + "(SELECT owner_name FROM wms_owner o WHERE o.id = t.to_owner_id) to_owner_name, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = t.sku_id) sku_code, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = t.location_id) location_code, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = t.warehouse_id) warehouse_name "
                + "FROM wms_owner_transfer t" + where + " ORDER BY t.id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    // ==================== F-05 补货任务（含 F-12 PDA） ====================

    public Map<String, Object> replenishCreate(Map<String, Object> body) {
        Long ownerId = lng(body, "ownerId");
        Long wh = lng(body, "warehouseId");
        Long skuId = lng(body, "skuId");
        Long fromLoc = lng(body, "fromLocationId");
        Long toLoc = lng(body, "toLocationId");
        BigDecimal qty = dec(body, "qty");
        if (ownerId == null || wh == null || skuId == null || fromLoc == null || toLoc == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/warehouseId/skuId/fromLocationId/toLocationId 必填");
        }
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        }
        if (fromLoc.equals(toLoc)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "补货源库位与目标库位不能相同");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(wh);
        requireLocationInWarehouse(fromLoc, wh, "源库位");
        requireLocationInWarehouse(toLoc, wh, "目标库位");
        String batchNo = str(body, "batchNo");
        String batch = batchNo == null ? "" : batchNo;
        String reqId = str(body, "requestId");
        return idempotent(reqId, "REPLENISH_CREATE", () -> insertReplenishTask(ownerId, wh, skuId, batch, fromLoc, toLoc,
                qty, StringUtils.hasText(str(body, "source")) ? str(body, "source") : "MANUAL",
                str(body, "remark"), trimToNull(reqId)));
    }

    /**
     * 补货任务落库（口径唯一真源）：V5.3 {@code /v53/replenish/create} 与 V7.1 补货建议确认共用，
     * 只生成 CREATED 任务单，不执行补货、不改库存数量。调用方负责幂等包裹与范围守卫。
     */
    public Map<String, Object> insertReplenishTask(Long ownerId, Long warehouseId, Long skuId, String batchNo,
                                                   Long fromLocationId, Long toLocationId, BigDecimal qty,
                                                   String source, String remark, String requestId) {
        requireAvailable(warehouseId, ownerId, skuId, fromLocationId, batchNo == null ? "" : batchNo, qty, "补货源库位");
        long id = IdWorker.getId();
        String taskNo = "RP" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
        jdbcTemplate.update("""
                INSERT INTO wms_replenish_task
                    (id, task_no, owner_id, warehouse_id, sku_id, batch_no, from_location_id, to_location_id,
                     plan_qty, moved_qty, status, source, request_id, remark, create_by, create_time, update_by, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 'CREATED', ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                """, id, taskNo, ownerId, warehouseId, skuId, batchNo == null ? "" : batchNo,
                fromLocationId, toLocationId, qty, StringUtils.hasText(source) ? source : "MANUAL",
                trimToNull(requestId), remark, operator(), operator());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", String.valueOf(id));
        r.put("taskNo", taskNo);
        r.put("status", "CREATED");
        r.put("planQty", plain(qty));
        return r;
    }

    public Map<String, Object> replenishExecute(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        return idempotent(str(body, "requestId"), "REPLENISH_EXECUTE", () -> doReplenishExecute(taskNo));
    }

    public Map<String, Object> replenishCancel(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        return idempotent(str(body, "requestId"), "REPLENISH_CANCEL", () -> {
            Map<String, Object> t = requireTask("wms_replenish_task", taskNo, "补货任务");
            ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
            warehouseScopeGuard.assertWriteWarehouse(toLong(t.get("warehouse_id")));
            int n = update("UPDATE wms_replenish_task SET status = 'CANCELLED', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", operator(), toLong(t.get("id")));
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + t.get("status"));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("taskNo", taskNo);
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> replenishPage(Map<String, Object> body) {
        return taskPage("wms_replenish_task", "task_no", body, "补货");
    }

    private Map<String, Object> doReplenishExecute(String taskNo) {
        Map<String, Object> t = requireTask("wms_replenish_task", taskNo, "补货任务");
        ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
        Long wh = toLong(t.get("warehouse_id"));
        warehouseScopeGuard.assertWriteWarehouse(wh);
        String st = String.valueOf(t.get("status"));
        if (!"CREATED".equals(st)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许执行：" + st);
        }
        moveOne("wms_replenish_task", t, "REPLENISH_OUT", "REPLENISH_IN", "补货移出 → 目标库位", "补货移入 ← 源库位", taskNo);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("taskNo", taskNo);
        r.put("status", "DONE");
        r.put("movedQty", plain(toDec(t.get("plan_qty"))));
        return r;
    }

    /** 补货/下架共用的「一出一进」执行：先条件更新占位 DONE，库存异常回滚状态为 CREATED */
    private void moveOne(String table, Map<String, Object> t, String outType, String inType,
                         String outRemark, String inRemark, String docNo) {
        Long id = toLong(t.get("id"));
        Long wh = toLong(t.get("warehouse_id"));
        Long ownerId = toLong(t.get("owner_id"));
        Long skuId = toLong(t.get("sku_id"));
        Long fromLoc = toLong(t.get("from_location_id"));
        Long toLoc = toLong(t.get("to_location_id"));
        String batch = t.get("batch_no") == null ? "" : String.valueOf(t.get("batch_no"));
        BigDecimal qty = toDec(t.get("plan_qty") != null ? t.get("plan_qty") : t.get("qty"));
        Map<String, Object> inv = requireAvailable(wh, ownerId, skuId, fromLoc, batch, qty, "源库位");
        int n;
        if ("wms_off_shelf_task".equals(table)) {
            // 下架任务表没有 moved_qty 列
            n = update("UPDATE " + table + " SET status = 'DONE', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", operator(), id);
        } else {
            n = update("UPDATE " + table + " SET status = 'DONE', moved_qty = ?, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", qty, operator(), id);
        }
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "任务状态已变化，请刷新后重试");
        }
        try {
            inventoryCoreService.decreaseOnHand(toLong(inv.get("id")), qty, outType, docNo, outRemark);
            InventoryKey toKey = new InventoryKey(wh, ownerId, skuId, toLoc, batch, null, null);
            inventoryCoreService.increaseOnHand(toKey, qty, inType, docNo, inRemark);
        } catch (RuntimeException e) {
            // 库存写入失败：回滚占位状态，保证重试可用（两段式补偿，与 V5.2 幂等占位清理同思路）
            update("UPDATE " + table + " SET status = 'CREATED', update_by = ?, update_time = NOW() WHERE id = ? AND status = 'DONE'", operator(), id);
            throw e;
        }
    }

    // ==================== F-07 下架任务 ====================

    public Map<String, Object> offShelfCreate(Map<String, Object> body) {
        Long ownerId = lng(body, "ownerId");
        Long wh = lng(body, "warehouseId");
        Long skuId = lng(body, "skuId");
        Long fromLoc = lng(body, "fromLocationId");
        Long toLoc = lng(body, "toLocationId");
        BigDecimal qty = dec(body, "qty");
        if (ownerId == null || wh == null || skuId == null || fromLoc == null || toLoc == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/warehouseId/skuId/fromLocationId/toLocationId 必填");
        }
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        }
        if (fromLoc.equals(toLoc)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "下架源库位与暂存位不能相同");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(wh);
        requireLocationInWarehouse(fromLoc, wh, "下架源库位");
        requireLocationInWarehouse(toLoc, wh, "暂存库位");
        String batchNo = str(body, "batchNo");
        String batch = batchNo == null ? "" : batchNo;
        String reqId = str(body, "requestId");
        return idempotent(reqId, "OFF_SHELF_CREATE", () -> {
            requireAvailable(wh, ownerId, skuId, fromLoc, batch, qty, "下架源库位");
            long id = IdWorker.getId();
            String taskNo = "OF" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            jdbcTemplate.update("""
                    INSERT INTO wms_off_shelf_task
                        (id, task_no, owner_id, warehouse_id, sku_id, batch_no, from_location_id, to_location_id,
                         qty, status, reason, request_id, remark, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, taskNo, ownerId, wh, skuId, batch, fromLoc, toLoc, qty,
                    str(body, "reason"), trimToNull(reqId), str(body, "remark"), operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("taskNo", taskNo);
            r.put("status", "CREATED");
            r.put("qty", plain(qty));
            return r;
        });
    }

    public Map<String, Object> offShelfExecute(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        return idempotent(str(body, "requestId"), "OFF_SHELF_EXECUTE", () -> {
            Map<String, Object> t = requireTask("wms_off_shelf_task", taskNo, "下架任务");
            ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
            warehouseScopeGuard.assertWriteWarehouse(toLong(t.get("warehouse_id")));
            String st = String.valueOf(t.get("status"));
            if (!"CREATED".equals(st)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许执行：" + st);
            }
            moveOne("wms_off_shelf_task", t, "OFF_SHELF_OUT", "OFF_SHELF_IN",
                    "下架移出 → 暂存位", "下架移入 ← 原库位", taskNo);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("taskNo", taskNo);
            r.put("status", "DONE");
            r.put("qty", plain(toDec(t.get("qty"))));
            return r;
        });
    }

    public Map<String, Object> offShelfCancel(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        return idempotent(str(body, "requestId"), "OFF_SHELF_CANCEL", () -> {
            Map<String, Object> t = requireTask("wms_off_shelf_task", taskNo, "下架任务");
            ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
            warehouseScopeGuard.assertWriteWarehouse(toLong(t.get("warehouse_id")));
            int n = update("UPDATE wms_off_shelf_task SET status = 'CANCELLED', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", operator(), toLong(t.get("id")));
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + t.get("status"));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("taskNo", taskNo);
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> offShelfPage(Map<String, Object> body) {
        return taskPage("wms_off_shelf_task", "task_no", body, "下架");
    }

    /** 补货/下架分页共用：表名与单号列由调用方传入（仅内部固定常量，无外部拼接） */
    private Map<String, Object> taskPage(String table, String noCol, Map<String, Object> body, String label) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE t.deleted = 0 ");
        String no = str(body, "taskNo");
        if (StringUtils.hasText(no)) {
            where.append(" AND t.").append(noCol).append(" LIKE ? ");
            args.add("%" + no + "%");
        }
        String status = str(body, "status");
        if (StringUtils.hasText(status)) {
            where.append(" AND t.status = ? ");
            args.add(status);
        }
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND t.warehouse_id = ? ");
            args.add(wh);
        } else {
            appendWarehouseScope(where, args, "t.warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM " + table + " t" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT t.*, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = t.sku_id) sku_code, "
                + "(SELECT sku_name FROM wms_sku s WHERE s.id = t.sku_id) sku_name, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = t.from_location_id) from_location_code, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = t.to_location_id) to_location_code, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = t.warehouse_id) warehouse_name "
                + "FROM " + table + " t" + where + " ORDER BY t.id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    // ==================== F-06 库位整理 ====================

    public Map<String, Object> locCleanSuggest(Map<String, Object> body) {
        Long ownerId = lng(body, "ownerId");
        Long wh = lng(body, "warehouseId");
        Long fromLoc = lng(body, "fromLocationId");
        Long toLoc = lng(body, "toLocationId");
        if (ownerId == null || wh == null || fromLoc == null || toLoc == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/warehouseId/fromLocationId/toLocationId 必填");
        }
        if (fromLoc.equals(toLoc)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "源库位与目标库位不能相同");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(wh);
        requireLocationInWarehouse(fromLoc, wh, "源库位");
        requireLocationInWarehouse(toLoc, wh, "目标库位");
        String cleanType = StringUtils.hasText(str(body, "cleanType")) ? str(body, "cleanType") : "RELOCATE";
        if (!CLEAN_TYPES.contains(cleanType)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "cleanType 仅支持 RELOCATE/MERGE");
        }
        String reqId = str(body, "requestId");
        return idempotent(reqId, "LOC_CLEAN_SUGGEST", () -> {
            List<Map<String, Object>> invs = rows("SELECT id, sku_id, batch_no, qty_on_hand, qty_locked "
                    + "FROM wms_inventory.wms_inventory WHERE warehouse_id = ? AND owner_id = ? AND location_id = ? AND deleted = 0 "
                    + "AND (qty_on_hand - qty_locked) > 0 ORDER BY sku_id, batch_no", wh, ownerId, fromLoc);
            if (invs.isEmpty()) {
                throw new BusinessException(BizCode.FIELD_READONLY, "源库位没有可整理的可用库存");
            }
            long id = IdWorker.getId();
            String orderNo = "LC" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            BigDecimal totalQty = BigDecimal.ZERO;
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map<String, Object> inv : invs) {
                BigDecimal sug = toDec(inv.get("qtyOnHand")).subtract(toDec(inv.get("qtyLocked")));
                totalQty = totalQty.add(sug);
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("skuId", inv.get("skuId"));
                item.put("batchNo", inv.get("batchNo") == null ? "" : inv.get("batchNo"));
                item.put("inventoryId", inv.get("id"));
                item.put("suggestQty", plain(sug));
                items.add(item);
            }
            jdbcTemplate.update("""
                    INSERT INTO wms_loc_clean_order
                        (id, order_no, owner_id, warehouse_id, from_location_id, to_location_id, clean_type, status,
                         item_count, total_qty, request_id, remark, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, orderNo, ownerId, wh, fromLoc, toLoc, cleanType, items.size(), totalQty,
                    trimToNull(reqId), str(body, "remark"), operator(), operator());
            for (Map<String, Object> item : items) {
                jdbcTemplate.update("""
                        INSERT INTO wms_loc_clean_item (id, order_id, order_no, sku_id, batch_no, inventory_id, suggest_qty, moved_qty, status)
                        VALUES (?, ?, ?, ?, ?, ?, ?, 0, 'PENDING')
                        """, IdWorker.getId(), id, orderNo, toLong(item.get("skuId")), item.get("batchNo"),
                        toLong(item.get("inventoryId")), new BigDecimal(String.valueOf(item.get("suggestQty"))));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("orderNo", orderNo);
            r.put("status", "CREATED");
            r.put("cleanType", cleanType);
            r.put("itemCount", items.size());
            r.put("totalQty", plain(totalQty));
            r.put("items", items);
            return r;
        });
    }

    public Map<String, Object> locCleanConfirm(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        return idempotent(str(body, "requestId"), "LOC_CLEAN_CONFIRM", () -> {
            Map<String, Object> o = requireCleanOrder(id);
            ownerScopeGuard.assertOwnerAllowed(toLong(o.get("owner_id")));
            Long wh = toLong(o.get("warehouse_id"));
            warehouseScopeGuard.assertWriteWarehouse(wh);
            String st = String.valueOf(o.get("status"));
            if (!"CREATED".equals(st)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许确认：" + st);
            }
            String orderNo = String.valueOf(o.get("order_no"));
            int n = update("UPDATE wms_loc_clean_order SET status = 'CONFIRMED', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", operator(), id);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "整理单状态已变化，请刷新后重试");
            }
            Long ownerId = toLong(o.get("owner_id"));
            Long toLoc = toLong(o.get("to_location_id"));
            BigDecimal moved = BigDecimal.ZERO;
            int movedItems = 0;
            List<Map<String, Object>> items = rows("SELECT * FROM wms_loc_clean_item WHERE order_id = ? ORDER BY id", id);
            try {
                for (Map<String, Object> it : items) {
                    BigDecimal q = toDec(it.get("suggestQty"));
                    Long skuId = toLong(it.get("skuId"));
                    String batch = it.get("batchNo") == null ? "" : String.valueOf(it.get("batchNo"));
                    // 以生成时的库存行为准；若已被挪走则按当前可用量取小，避免超扣
                    Map<String, Object> inv = one("SELECT id, qty_on_hand, qty_locked FROM wms_inventory.wms_inventory "
                            + "WHERE id = ? AND deleted = 0", toLong(it.get("inventoryId")));
                    if (inv == null) continue;
                    BigDecimal avail = toDec(inv.get("qty_on_hand")).subtract(toDec(inv.get("qty_locked")));
                    if (avail.signum() <= 0) continue;
                    BigDecimal move = q.min(avail);
                    inventoryCoreService.decreaseOnHand(toLong(inv.get("id")), move, "LOC_CLEAN_OUT", orderNo,
                            "库位整理移出 → 目标库位");
                    InventoryKey toKey = new InventoryKey(wh, ownerId, skuId, toLoc, batch, null, null);
                    inventoryCoreService.increaseOnHand(toKey, move, "LOC_CLEAN_IN", orderNo, "库位整理移入 ← 源库位");
                    update("UPDATE wms_loc_clean_item SET moved_qty = ?, status = 'MOVED' WHERE id = ?", move, toLong(it.get("id")));
                    moved = moved.add(move);
                    movedItems++;
                }
            } catch (RuntimeException e) {
                update("UPDATE wms_loc_clean_order SET status = 'CREATED', update_by = ?, update_time = NOW() WHERE id = ? AND status = 'CONFIRMED'", operator(), id);
                throw e;
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("orderNo", orderNo);
            r.put("status", "CONFIRMED");
            r.put("itemCount", movedItems);
            r.put("movedQty", plain(moved));
            return r;
        });
    }

    public Map<String, Object> locCleanCancel(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        return idempotent(str(body, "requestId"), "LOC_CLEAN_CANCEL", () -> {
            Map<String, Object> o = requireCleanOrder(id);
            ownerScopeGuard.assertOwnerAllowed(toLong(o.get("owner_id")));
            warehouseScopeGuard.assertWriteWarehouse(toLong(o.get("warehouse_id")));
            int n = update("UPDATE wms_loc_clean_order SET status = 'CANCELLED', remark = IFNULL(?, remark), update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", str(body, "reason"), operator(), id);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + o.get("status"));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> locCleanPage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE o.deleted = 0 ");
        String orderNo = str(body, "orderNo");
        if (StringUtils.hasText(orderNo)) {
            where.append(" AND o.order_no LIKE ? ");
            args.add("%" + orderNo + "%");
        }
        String status = str(body, "status");
        if (StringUtils.hasText(status)) {
            where.append(" AND o.status = ? ");
            args.add(status);
        }
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND o.warehouse_id = ? ");
            args.add(wh);
        } else {
            appendWarehouseScope(where, args, "o.warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_loc_clean_order o" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT o.*, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = o.from_location_id) from_location_code, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = o.to_location_id) to_location_code, "
                + "(SELECT owner_name FROM wms_owner ow WHERE ow.id = o.owner_id) owner_name "
                + "FROM wms_loc_clean_order o" + where + " ORDER BY o.id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    public Map<String, Object> locCleanDetail(Long id) {
        Map<String, Object> o = requireCleanOrder(id);
        ownerScopeGuard.assertQueryAllowed(toLong(o.get("owner_id")));
        warehouseScopeGuard.assertQueryWarehouse(toLong(o.get("warehouse_id")));
        Map<String, Object> out = new LinkedHashMap<>();
        List<Map<String, Object>> head = rows("SELECT o.*, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = o.from_location_id) from_location_code, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = o.to_location_id) to_location_code "
                + "FROM wms_loc_clean_order o WHERE o.id = ?", id);
        if (!head.isEmpty()) out.putAll(head.get(0));
        out.put("items", rows("SELECT i.*, (SELECT sku_code FROM wms_sku s WHERE s.id = i.sku_id) sku_code "
                + "FROM wms_loc_clean_item i WHERE i.order_id = ? ORDER BY i.id", id));
        return out;
    }

    // ==================== F-09 拣货任务合并 ====================

    public Map<String, Object> pickMergeCandidates(Map<String, Object> body) {
        Long wh = lng(body, "warehouseId");
        if (wh != null) warehouseScopeGuard.assertQueryWarehouse(wh);
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT pt.location_id, pt.batch_no, pt.sku_id,
                       COUNT(*) task_count,
                       SUM(GREATEST(IFNULL(pt.task_qty, 0) - IFNULL(pt.picked_qty, 0), 0)) total_qty,
                       GROUP_CONCAT(pt.id ORDER BY pt.id) task_ids,
                       GROUP_CONCAT(DISTINCT o.order_no ORDER BY o.order_no) order_nos,
                       (SELECT location_code FROM wms_location l WHERE l.id = pt.location_id) location_code,
                       (SELECT sku_code FROM wms_sku s WHERE s.id = pt.sku_id) sku_code
                FROM wms_pick_task pt JOIN wms_outbound_order o ON o.id = pt.order_id
                WHERE pt.deleted = 0 AND pt.status IN ('PENDING','ASSIGNED') AND o.deleted = 0
                """);
        if (wh != null) {
            sql.append(" AND o.warehouse_id = ? ");
            args.add(wh);
        } else {
            Set<Long> whs = warehouseScopeGuard.allowedOrNull();
            if (whs != null) sql.append(" AND o.warehouse_id IN (").append(inClause(whs)).append(") ");
        }
        Long loc = lng(body, "locationId");
        if (loc != null) {
            sql.append(" AND pt.location_id = ? ");
            args.add(loc);
        }
        String batch = str(body, "batchNo");
        if (batch != null) {
            sql.append(" AND pt.batch_no = ? ");
            args.add(batch);
        }
        Long sku = lng(body, "skuId");
        if (sku != null) {
            sql.append(" AND pt.sku_id = ? ");
            args.add(sku);
        }
        sql.append(" GROUP BY pt.location_id, pt.batch_no, pt.sku_id HAVING COUNT(*) >= 2 ORDER BY COUNT(*) DESC LIMIT 100");
        List<Map<String, Object>> groups = new ArrayList<>();
        for (Map<String, Object> g : rows(sql.toString(), args.toArray())) {
            Map<String, Object> row = new LinkedHashMap<>(g);
            row.put("taskCount", intOf(g.get("taskCount")));
            row.put("taskIds", splitCsv(g.get("taskIds")));
            row.put("orderNos", splitCsv(g.get("orderNos")));
            groups.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("groups", groups);
        return out;
    }

    public Map<String, Object> pickMerge(Map<String, Object> body) {
        Long wh = lng(body, "warehouseId");
        Long loc = lng(body, "locationId");
        Long sku = lng(body, "skuId");
        if (wh == null || loc == null || sku == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/locationId/skuId 必填");
        }
        warehouseScopeGuard.assertWriteWarehouse(wh);
        String batch = str(body, "batchNo");
        String batchVal = batch == null ? "" : batch;
        return idempotent(str(body, "requestId"), "PICK_MERGE", () -> {
            List<Map<String, Object>> tasks = rows("SELECT pt.id, pt.order_id, pt.task_qty, pt.picked_qty, pt.owner_id, o.order_no "
                    + "FROM wms_pick_task pt JOIN wms_outbound_order o ON o.id = pt.order_id "
                    + "WHERE pt.deleted = 0 AND pt.status IN ('PENDING','ASSIGNED') AND o.deleted = 0 "
                    + "AND o.warehouse_id = ? AND pt.location_id = ? AND pt.batch_no = ? AND pt.sku_id = ? ORDER BY pt.id",
                    wh, loc, batchVal, sku);
            if (tasks.size() < 2) {
                throw new BusinessException(BizCode.FIELD_READONLY,
                        "该库位/批次/SKU 下待拣任务不足 2 张（当前 " + tasks.size() + " 张），无需合并");
            }
            List<String> ids = new ArrayList<>();
            LinkedHashSet<String> orderNos = new LinkedHashSet<>();
            BigDecimal total = BigDecimal.ZERO;
            Long ownerId = null;
            for (Map<String, Object> t : tasks) {
                ids.add(String.valueOf(t.get("id")));
                orderNos.add(String.valueOf(t.get("orderNo")));
                total = total.add(toDec(t.get("taskQty")).subtract(toDec(t.get("pickedQty"))));
                if (ownerId == null) ownerId = toLong(t.get("ownerId"));
            }
            long id = IdWorker.getId();
            String mergeNo = "PM" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            jdbcTemplate.update("""
                    INSERT INTO wms_pick_merge
                        (id, merge_no, warehouse_id, owner_id, location_id, batch_no, sku_id, task_ids, order_nos,
                         task_count, total_qty, status, request_id, remark, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, mergeNo, wh, ownerId, loc, batchVal, sku, String.join(",", ids), String.join(",", orderNos),
                    tasks.size(), total, trimToNull(str(body, "requestId")), str(body, "remark"), operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("mergeNo", mergeNo);
            r.put("status", "OPEN");
            r.put("taskCount", tasks.size());
            r.put("totalQty", plain(total));
            r.put("orderNos", new ArrayList<>(orderNos));
            return r;
        });
    }

    public Map<String, Object> pickMergeFinish(Map<String, Object> body) {
        String mergeNo = str(body, "mergeNo");
        if (!StringUtils.hasText(mergeNo)) throw new BusinessException(BizCode.BIZ_FAIL, "mergeNo 必填");
        return idempotent(str(body, "requestId"), "PICK_MERGE_FINISH", () -> {
            Map<String, Object> m = requireMerge(mergeNo);
            warehouseScopeGuard.assertWriteWarehouse(toLong(m.get("warehouse_id")));
            if (!"OPEN".equals(String.valueOf(m.get("status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许结束：" + m.get("status"));
            }
            List<Long> ids = splitCsv(m.get("task_ids")).stream().map(Long::valueOf).collect(Collectors.toList());
            if (ids.isEmpty()) {
                throw new BusinessException(BizCode.FIELD_READONLY, "合并单没有源任务");
            }
            String in = ids.stream().map(String::valueOf).collect(Collectors.joining(","));
            int remain = count("SELECT COUNT(*) FROM wms_pick_task WHERE id IN (" + in + ") AND status <> 'DONE'");
            if (remain > 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "尚有 " + remain + " 张源拣货任务未拣完，不能结束合并单");
            }
            int n = update("UPDATE wms_pick_merge SET status = 'DONE', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'OPEN' AND deleted = 0", operator(), toLong(m.get("id")));
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "合并单状态已变化，请刷新后重试");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("mergeNo", mergeNo);
            r.put("status", "DONE");
            return r;
        });
    }

    public Map<String, Object> pickMergeCancel(Map<String, Object> body) {
        String mergeNo = str(body, "mergeNo");
        if (!StringUtils.hasText(mergeNo)) throw new BusinessException(BizCode.BIZ_FAIL, "mergeNo 必填");
        return idempotent(str(body, "requestId"), "PICK_MERGE_CANCEL", () -> {
            Map<String, Object> m = requireMerge(mergeNo);
            warehouseScopeGuard.assertWriteWarehouse(toLong(m.get("warehouse_id")));
            int n = update("UPDATE wms_pick_merge SET status = 'CANCELLED', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'OPEN' AND deleted = 0", operator(), toLong(m.get("id")));
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + m.get("status"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("mergeNo", mergeNo);
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> pickMergePage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE m.deleted = 0 ");
        String no = str(body, "mergeNo");
        if (StringUtils.hasText(no)) {
            where.append(" AND m.merge_no LIKE ? ");
            args.add("%" + no + "%");
        }
        String status = str(body, "status");
        if (StringUtils.hasText(status)) {
            where.append(" AND m.status = ? ");
            args.add(status);
        }
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND m.warehouse_id = ? ");
            args.add(wh);
        } else {
            appendWarehouseScope(where, args, "m.warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_pick_merge m" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT m.*, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = m.location_id) location_code, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = m.sku_id) sku_code "
                + "FROM wms_pick_merge m" + where + " ORDER BY m.id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    // ==================== F-10 PDA 盲收 ====================

    public Map<String, Object> blindLookup(String inboundOrderNo) {
        Map<String, Object> o = one("SELECT id, order_no, status, warehouse_id, owner_id FROM wms_inbound_order "
                + "WHERE order_no = ? AND deleted = 0 LIMIT 1", inboundOrderNo);
        if (o == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "入库单不存在：" + inboundOrderNo);
        }
        warehouseScopeGuard.assertQueryWarehouse(toLong(o.get("warehouse_id")));
        ownerScopeGuard.assertQueryAllowed(toLong(o.get("owner_id")));
        // 字段白名单：盲收只给「该收什么」，不给任何数量字段（口径同 V3.2 盲盘）
        List<Map<String, Object>> rawItems = rows("SELECT i.id item_id, i.sku_id, s.sku_code, s.sku_name "
                + "FROM wms_inbound_order_item i LEFT JOIN wms_sku s ON s.id = i.sku_id "
                + "WHERE i.order_id = ? AND i.deleted = 0 ORDER BY i.line_no", toLong(o.get("id")));
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> it : rawItems) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", it.get("itemId"));
            row.put("skuId", it.get("skuId"));
            row.put("skuCode", it.get("skuCode"));
            row.put("skuName", it.get("skuName"));
            items.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("inboundOrderNo", o.get("order_no"));
        out.put("status", o.get("status"));
        out.put("warehouseId", String.valueOf(o.get("warehouse_id")));
        out.put("ownerId", String.valueOf(o.get("owner_id")));
        out.put("items", items);
        return out;
    }

    public Map<String, Object> blindSubmit(Map<String, Object> body) {
        String inboundOrderNo = str(body, "inboundOrderNo");
        Long skuId = lng(body, "skuId");
        BigDecimal qty = dec(body, "receivedQty");
        if (!StringUtils.hasText(inboundOrderNo) || skuId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "inboundOrderNo/skuId 必填");
        }
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "receivedQty 必须大于 0");
        }
        return idempotent(str(body, "requestId"), "BLIND_RECEIVE", () -> {
            Map<String, Object> o = one("SELECT id, order_no, status, warehouse_id, owner_id FROM wms_inbound_order "
                    + "WHERE order_no = ? AND deleted = 0 LIMIT 1", inboundOrderNo);
            if (o == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "入库单不存在：" + inboundOrderNo);
            }
            Long wh = toLong(o.get("warehouse_id"));
            warehouseScopeGuard.assertWriteWarehouse(wh);
            ownerScopeGuard.assertOwnerAllowed(toLong(o.get("owner_id")));
            if ("CANCELLED".equals(String.valueOf(o.get("status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "入库单已取消，不可盲收");
            }
            if (count("SELECT COUNT(*) FROM wms_inbound_order_item WHERE order_id = ? AND sku_id = ? AND deleted = 0",
                    toLong(o.get("id")), skuId) == 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "该 SKU 不在入库单明细中，请核对后再提交");
            }
            Long loc = lng(body, "locationId");
            if (loc != null) requireLocationInWarehouse(loc, wh, "收货库位");
            long id = IdWorker.getId();
            String recordNo = "BR" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            jdbcTemplate.update("""
                    INSERT INTO wms_blind_receive
                        (id, record_no, inbound_order_no, warehouse_id, owner_id, sku_id, location_id, received_qty,
                         operator, request_id, remark, create_by, create_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                    """, id, recordNo, inboundOrderNo, wh, toLong(o.get("owner_id")), skuId, loc, qty,
                    operator(), trimToNull(str(body, "requestId")), str(body, "remark"), operator());
            // 盲收只回实收，不回显计划量/差异（差异由后台盲收记录页核对）
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("recordNo", recordNo);
            r.put("receivedQty", plain(qty));
            return r;
        });
    }

    public Map<String, Object> blindPage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        String no = str(body, "inboundOrderNo");
        if (StringUtils.hasText(no)) {
            where.append(" AND b.inbound_order_no LIKE ? ");
            args.add("%" + no + "%");
        }
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND b.warehouse_id = ? ");
            args.add(wh);
        } else {
            appendWarehouseScope(where, args, "b.warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_blind_receive b" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT b.*, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = b.sku_id) sku_code, "
                + "(SELECT i.expected_qty FROM wms_inbound_order_item i JOIN wms_inbound_order o ON o.id = i.order_id "
                + "   WHERE o.order_no = b.inbound_order_no AND i.sku_id = b.sku_id AND i.deleted = 0 LIMIT 1) expected_qty "
                + "FROM wms_blind_receive b" + where + " ORDER BY b.id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    // ==================== F-11 移动端退货收货（复用 V5.1 内核） ====================

    public Map<String, Object> pdaReturnScan(String rmaNo) {
        Map<String, Object> r = one("SELECT r.*, (SELECT sku_code FROM wms_sku s WHERE s.id = r.sku_id) sku_code, "
                + "(SELECT sku_name FROM wms_sku s WHERE s.id = r.sku_id) sku_name "
                + "FROM wms_inventory.wms_return_request r WHERE r.rma_no = ? AND r.deleted = 0 LIMIT 1", rmaNo);
        if (r == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "退货预约单不存在：" + rmaNo);
        }
        ownerScopeGuard.assertQueryAllowed(toLong(r.get("owner_id")));
        warehouseScopeGuard.assertQueryWarehouse(toLong(r.get("warehouse_id")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rmaNo", r.get("rma_no"));
        out.put("status", r.get("status"));
        out.put("ownerId", String.valueOf(r.get("owner_id")));
        out.put("warehouseId", String.valueOf(r.get("warehouse_id")));
        out.put("skuId", String.valueOf(r.get("sku_id")));
        out.put("skuCode", r.get("sku_code"));
        out.put("skuName", r.get("sku_name"));
        out.put("batchNo", r.get("batch_no"));
        out.put("planQty", plain(toDec(r.get("plan_qty"))));
        out.put("reasonCode", r.get("reason_code"));
        return out;
    }

    public Map<String, Object> pdaReturnReceive(Map<String, Object> body) {
        String rmaNo = str(body, "rmaNo");
        if (!StringUtils.hasText(rmaNo)) throw new BusinessException(BizCode.BIZ_FAIL, "rmaNo 必填");
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("rmaNo", rmaNo);
        req.put("requestId", str(body, "requestId"));
        req.put("receivedQty", body.get("receivedQty"));
        req.put("goodLocationId", body.get("goodLocationId"));
        req.put("badLocationId", body.get("badLocationId"));
        req.put("remark", str(body, "remark"));
        return v51ReturnService.receiptCreate(req);
    }

    public Map<String, Object> pdaReturnPutaway(Map<String, Object> body) {
        String receiptNo = str(body, "receiptNo");
        if (!StringUtils.hasText(receiptNo)) throw new BusinessException(BizCode.BIZ_FAIL, "receiptNo 必填");
        String qcResult = StringUtils.hasText(str(body, "qcResult")) ? str(body, "qcResult") : "GOOD";
        Map<String, Object> rr = one("SELECT id, owner_id, warehouse_id, status FROM wms_inventory.wms_return_receipt WHERE receipt_no = ? AND deleted = 0", receiptNo);
        if (rr == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "退货收货单不存在：" + receiptNo);
        }
        ownerScopeGuard.assertOwnerAllowed(toLong(rr.get("owner_id")));
        warehouseScopeGuard.assertWriteWarehouse(toLong(rr.get("warehouse_id")));
        Long rid = toLong(rr.get("id"));
        String reqBase = str(body, "requestId");
        Map<String, Object> qc = new LinkedHashMap<>();
        qc.put("id", String.valueOf(rid));
        qc.put("qcResult", qcResult);
        if (StringUtils.hasText(reqBase)) qc.put("requestId", reqBase + "-QC");
        v51ReturnService.receiptQc(qc);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("id", String.valueOf(rid));
        if (StringUtils.hasText(reqBase)) p.put("requestId", reqBase);
        return v51ReturnService.receiptPutaway(p);
    }

    // ==================== F-12 移动端补货 ====================

    public Map<String, Object> pdaReplenishTasks(String status) {
        String me = operator();
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT t.task_no, t.batch_no, t.plan_qty, t.status, t.assignee, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = t.from_location_id) from_location_code, "
                + "(SELECT location_code FROM wms_location l WHERE l.id = t.to_location_id) to_location_code, "
                + "(SELECT sku_code FROM wms_sku s WHERE s.id = t.sku_id) sku_code, "
                + "(SELECT sku_name FROM wms_sku s WHERE s.id = t.sku_id) sku_name "
                + "FROM wms_replenish_task t WHERE t.deleted = 0 AND (t.assignee IS NULL OR t.assignee = ?) ");
        args.add(me);
        String st = StringUtils.hasText(status) ? status : "CREATED";
        sql.append(" AND t.status = ? ");
        args.add(st);
        Set<Long> whs = warehouseScopeGuard.allowedOrNull();
        if (whs != null) {
            sql.append(" AND t.warehouse_id IN (").append(inClause(whs)).append(") ");
        }
        sql.append(" ORDER BY t.id DESC LIMIT 100");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", rows(sql.toString(), args.toArray()));
        return out;
    }

    public Map<String, Object> pdaReplenishScan(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        String locationCode = str(body, "locationCode");
        String skuCode = str(body, "skuCode");
        if (!StringUtils.hasText(taskNo) || !StringUtils.hasText(locationCode) || !StringUtils.hasText(skuCode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "taskNo/locationCode/skuCode 必填");
        }
        Map<String, Object> t = requireTask("wms_replenish_task", taskNo, "补货任务");
        warehouseScopeGuard.assertWriteWarehouse(toLong(t.get("warehouse_id")));
        if (!"CREATED".equals(String.valueOf(t.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许扫码作业：" + t.get("status"));
        }
        Map<String, Object> loc = one("SELECT id, location_code FROM wms_location WHERE id = ? AND deleted = 0", toLong(t.get("from_location_id")));
        Map<String, Object> sku = one("SELECT id, sku_code, barcode FROM wms_sku WHERE id = ? AND deleted = 0", toLong(t.get("sku_id")));
        if (loc == null || !locationCode.equals(String.valueOf(loc.get("location_code")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "库位校验失败：请扫描源库位 " + (loc == null ? "-" : loc.get("location_code")));
        }
        boolean skuOk = sku != null && (skuCode.equals(String.valueOf(sku.get("sku_code"))) || skuCode.equals(String.valueOf(sku.get("barcode"))));
        if (!skuOk) {
            throw new BusinessException(BizCode.FIELD_READONLY, "条码校验失败：与任务 SKU 不一致");
        }
        // 首个扫码人认领任务（assignee），后续只允许本人确认
        update("UPDATE wms_replenish_task SET assignee = ?, update_by = ?, update_time = NOW() "
                + "WHERE id = ? AND assignee IS NULL AND status = 'CREATED'", operator(), operator(), toLong(t.get("id")));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("taskNo", taskNo);
        out.put("matched", true);
        out.put("planQty", plain(toDec(t.get("plan_qty"))));
        out.put("fromLocationCode", loc.get("location_code"));
        return out;
    }

    public Map<String, Object> pdaReplenishConfirm(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        return idempotent(str(body, "requestId"), "PDA_REPLENISH_CONFIRM", () -> {
            Map<String, Object> t = requireTask("wms_replenish_task", taskNo, "补货任务");
            String assignee = t.get("assignee") == null ? null : String.valueOf(t.get("assignee"));
            if (assignee != null && !assignee.equals(operator())) {
                throw new BusinessException(BizCode.FIELD_READONLY, "该补货任务已被 " + assignee + " 认领");
            }
            return doReplenishExecute(taskNo);
        });
    }

    // ==================== F-16 异常升级规则 ====================

    public Map<String, Object> escalationRuleSave(Map<String, Object> body) {
        Long id = lng(body, "id");
        String code = str(body, "ruleCode");
        String name = str(body, "ruleName");
        Integer threshold = body.get("thresholdMinutes") == null ? null : Integer.valueOf(String.valueOf(body.get("thresholdMinutes")).trim());
        if (!StringUtils.hasText(code) || !StringUtils.hasText(name) || threshold == null || threshold <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ruleCode/ruleName/thresholdMinutes(>0) 必填");
        }
        String role = StringUtils.hasText(str(body, "escalateToRole")) ? str(body, "escalateToRole") : "warehouse_manager";
        Integer enabled = body.get("enabled") == null ? 1 : (boolOf(body.get("enabled")) ? 1 : 0);
        return idempotent(str(body, "requestId"), "ESC_RULE_SAVE", () -> {
            if (id == null) {
                if (count("SELECT COUNT(*) FROM wms_escalation_rule WHERE rule_code = ? AND deleted = 0", code) > 0) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "规则编码已存在：" + code);
                }
                long newId = IdWorker.getId();
                jdbcTemplate.update("""
                        INSERT INTO wms_escalation_rule
                            (id, rule_code, rule_name, source_type, threshold_minutes, escalate_to_role, notify_channel,
                             enabled, remark, create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, 'EXCEPTION', ?, ?, 'SITE', ?, ?, ?, NOW(), ?, NOW(), 0)
                        """, newId, code, name, threshold, role, enabled, str(body, "remark"), operator(), operator());
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("id", String.valueOf(newId));
                r.put("ruleCode", code);
                return r;
            }
            if (count("SELECT COUNT(*) FROM wms_escalation_rule WHERE rule_code = ? AND id <> ? AND deleted = 0", code, id) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "规则编码已存在：" + code);
            }
            int n = update("UPDATE wms_escalation_rule SET rule_code = ?, rule_name = ?, threshold_minutes = ?, escalate_to_role = ?, "
                            + "enabled = ?, remark = ?, update_by = ?, update_time = NOW() WHERE id = ? AND deleted = 0",
                    code, name, threshold, role, enabled, str(body, "remark"), operator(), id);
            if (n == 0) throw new BusinessException(BizCode.NOT_FOUND, "规则不存在：" + id);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("ruleCode", code);
            return r;
        });
    }

    public Map<String, Object> escalationRulePage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        if (body.get("enabled") != null && StringUtils.hasText(String.valueOf(body.get("enabled")))) {
            where.append(" AND enabled = ? ");
            args.add(boolOf(body.get("enabled")) ? 1 : 0);
        }
        int total = count("SELECT COUNT(*) FROM wms_escalation_rule" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_escalation_rule" + where + " ORDER BY id LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    public Map<String, Object> escalationRun(Map<String, Object> body) {
        // 允许注入参考时间便于 e2e 验证阈值边界；缺省用数据库当前时间
        String nowExpr = "NOW()";
        List<Map<String, Object>> rules = rows("SELECT * FROM wms_escalation_rule WHERE deleted = 0 AND enabled = 1 ORDER BY threshold_minutes ASC");
        int escalated = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (Map<String, Object> rule : rules) {
            Long ruleId = toLong(rule.get("id"));
            int threshold = intOf(rule.get("thresholdMinutes"));
            String role = String.valueOf(rule.get("escalateToRole"));
            String ruleCode = String.valueOf(rule.get("ruleCode"));
            List<Map<String, Object>> due = rows("SELECT e.id, e.exception_no, e.title FROM wms_exception_order e "
                    + "WHERE e.deleted = 0 AND e.status IN ('OPEN','PENDING') "
                    + "AND e.create_time < DATE_SUB(" + nowExpr + ", INTERVAL ? MINUTE) "
                    + "AND NOT EXISTS (SELECT 1 FROM wms_escalation_log l WHERE l.rule_id = ? AND l.biz_id = e.id) "
                    + "ORDER BY e.id", threshold, ruleId);
            for (Map<String, Object> e : due) {
                long logId = IdWorker.getId();
                int n = jdbcTemplate.update("""
                        INSERT IGNORE INTO wms_escalation_log
                            (id, rule_id, rule_code, source_type, biz_id, biz_no, escalated_to, notified, remark, created_at)
                        VALUES (?, ?, ?, 'EXCEPTION', ?, ?, ?, 1, ?, NOW())
                        """, logId, ruleId, ruleCode, toLong(e.get("id")), e.get("exceptionNo"),
                        role, "超时 " + threshold + " 分钟未处理，升级至 " + role);
                if (n == 1) {
                    jdbcTemplate.update("""
                            INSERT INTO wms_notify_message
                                (id, msg_no, title, content, msg_type, ref_id, receiver, read_flag, create_by, create_time, update_time, deleted)
                            VALUES (?, ?, ?, ?, 'ESCALATION', ?, ?, 0, 'system', NOW(), NOW(), 0)
                            """, IdWorker.getId(), "ES" + LocalDateTime.now().format(NO_FMT) + String.format("%03d", ThreadLocalRandom.current().nextInt(1000)),
                            "异常单超时升级：" + e.get("exceptionNo"),
                            "异常单 " + e.get("exceptionNo") + "（" + e.get("title") + "）超过 " + threshold + " 分钟未闭环，已升级至 " + role,
                            toLong(e.get("id")), role);
                    escalated++;
                    Map<String, Object> it = new LinkedHashMap<>();
                    it.put("ruleCode", ruleCode);
                    it.put("exceptionNo", e.get("exceptionNo"));
                    it.put("escalatedTo", role);
                    items.add(it);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scannedRules", rules.size());
        out.put("escalated", escalated);
        out.put("items", items);
        return out;
    }

    // ==================== F-14 字段级审计查询 ====================

    public Map<String, Object> auditPage(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        String bizType = str(body, "bizType");
        if (StringUtils.hasText(bizType)) {
            where.append(" AND biz_type = ? ");
            args.add(bizType);
        }
        String bizNo = str(body, "bizNo");
        if (StringUtils.hasText(bizNo)) {
            where.append(" AND biz_no LIKE ? ");
            args.add("%" + bizNo + "%");
        }
        String field = str(body, "fieldName");
        if (StringUtils.hasText(field)) {
            where.append(" AND field_name = ? ");
            args.add(field);
        }
        int total = count("SELECT COUNT(*) FROM wms_data_audit_log" + where, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_data_audit_log" + where
                + " ORDER BY operated_at DESC, id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    // ==================== F-15 差错率（三类来源） ====================

    public Map<String, Object> errorRate(Long warehouseId, Integer days) {
        warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        int d = days == null || days <= 0 ? 7 : days;
        List<Long> eff = new ArrayList<>();
        if (warehouseId != null) {
            eff.add(warehouseId);
        } else {
            Set<Long> whs = warehouseScopeGuard.allowedOrNull();
            if (whs != null) eff.addAll(whs);
        }
        if (warehouseId == null && warehouseScopeGuard.allowedOrNull() != null && eff.isEmpty()) {
            Map<String, Object> zero = new LinkedHashMap<>();
            zero.put("days", d);
            zero.put("exceptionOrders", 0);
            zero.put("checkDiff", 0);
            zero.put("shortPick", 0);
            zero.put("total", 0);
            zero.put("details", Map.of("exceptions", List.of(), "checkDiffs", List.of(), "shortPicks", List.of()));
            return zero;
        }
        String exIn = eff.isEmpty() ? "" : " AND warehouse_id IN (" + eff.stream().map(String::valueOf).collect(Collectors.joining(",")) + ") ";
        String oIn = eff.isEmpty() ? "" : " AND o.warehouse_id IN (" + eff.stream().map(String::valueOf).collect(Collectors.joining(",")) + ") ";

        int exCount = count("SELECT COUNT(*) FROM wms_exception_order WHERE deleted = 0 AND create_time >= DATE_SUB(NOW(), INTERVAL ? DAY)" + exIn, d);
        int chkCount = count("SELECT COUNT(*) FROM wms_pda_check_record c JOIN wms_outbound_order o ON o.id = c.order_id "
                + "WHERE c.deleted = 0 AND c.status = 'FAILED' AND c.create_time >= DATE_SUB(NOW(), INTERVAL ? DAY)" + oIn, d);
        int shortCount = count("SELECT COUNT(*) FROM wms_outbound_order_item oi JOIN wms_outbound_order o ON o.id = oi.order_id "
                + "WHERE oi.deleted = 0 AND IFNULL(oi.picked_qty, 0) > 0 AND IFNULL(oi.picked_qty, 0) < IFNULL(oi.order_qty, 0) "
                + "AND oi.update_time >= DATE_SUB(NOW(), INTERVAL ? DAY)" + oIn, d);

        Map<String, Object> details = new LinkedHashMap<>();
        details.put("exceptions", rows("SELECT id, exception_no, exception_type, status, warehouse_id, create_time FROM wms_exception_order "
                + "WHERE deleted = 0 AND create_time >= DATE_SUB(NOW(), INTERVAL ? DAY)" + exIn + " ORDER BY id DESC LIMIT 20", d));
        details.put("checkDiffs", rows("SELECT c.id, c.check_no, c.order_no, c.status, c.checked_at FROM wms_pda_check_record c "
                + "JOIN wms_outbound_order o ON o.id = c.order_id WHERE c.deleted = 0 AND c.status = 'FAILED' "
                + "AND c.create_time >= DATE_SUB(NOW(), INTERVAL ? DAY)" + oIn + " ORDER BY c.id DESC LIMIT 20", d));
        details.put("shortPicks", rows("SELECT oi.id, o.order_no, oi.sku_id, oi.order_qty, oi.picked_qty FROM wms_outbound_order_item oi "
                + "JOIN wms_outbound_order o ON o.id = oi.order_id WHERE oi.deleted = 0 AND IFNULL(oi.picked_qty, 0) > 0 "
                + "AND IFNULL(oi.picked_qty, 0) < IFNULL(oi.order_qty, 0) AND oi.update_time >= DATE_SUB(NOW(), INTERVAL ? DAY)"
                + oIn + " ORDER BY oi.id DESC LIMIT 20", d));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", d);
        out.put("exceptionOrders", exCount);
        out.put("checkDiff", chkCount);
        out.put("shortPick", shortCount);
        out.put("total", exCount + chkCount + shortCount);
        out.put("details", details);
        return out;
    }

    // ==================== F-13 仓库数据授权 ====================

    public Map<String, Object> whAuthList(Map<String, Object> body) {
        Long userId = lng(body, "userId");
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE uw.deleted = 0 ");
        if (userId != null) {
            where.append(" AND uw.user_id = ? ");
            args.add(userId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", rows("SELECT uw.id, uw.user_id, u.username, uw.warehouse_id, w.warehouse_code, w.warehouse_name "
                + "FROM sys_user_warehouse uw LEFT JOIN sys_user u ON u.id = uw.user_id "
                + "LEFT JOIN wms_warehouse w ON w.id = uw.warehouse_id" + where + " ORDER BY uw.user_id, uw.warehouse_id", args.toArray()));
        out.put("users", rows("SELECT id, username FROM sys_user WHERE deleted = 0 ORDER BY id"));
        return out;
    }

    public Map<String, Object> whAuthSave(Map<String, Object> body) {
        requireAdmin();
        Long userId = lng(body, "userId");
        if (userId == null) throw new BusinessException(BizCode.BIZ_FAIL, "userId 必填");
        if (count("SELECT COUNT(*) FROM sys_user WHERE id = ? AND deleted = 0", userId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "用户不存在：" + userId);
        }
        Object raw = body.get("warehouseIds");
        List<String> ids = new ArrayList<>();
        if (raw instanceof Iterable<?> it) {
            for (Object o : it) ids.add(String.valueOf(o));
        } else if (raw != null && StringUtils.hasText(String.valueOf(raw))) {
            ids.addAll(splitCsv(raw));
        }
        int n = 0;
        for (String s : ids) {
            Long wh = Long.valueOf(s.trim());
            if (count("SELECT COUNT(*) FROM wms_warehouse WHERE id = ? AND deleted = 0", wh) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "仓库不存在：" + wh);
            }
            n += jdbcTemplate.update("INSERT IGNORE INTO sys_user_warehouse (id, user_id, warehouse_id, create_by, create_time, deleted) "
                    + "VALUES (?, ?, ?, ?, NOW(), 0)", IdWorker.getId(), userId, wh, operator());
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("userId", String.valueOf(userId));
        r.put("granted", n);
        return r;
    }

    public Map<String, Object> whAuthRevoke(Map<String, Object> body) {
        requireAdmin();
        Long userId = lng(body, "userId");
        Long warehouseId = lng(body, "warehouseId");
        if (userId == null || warehouseId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "userId/warehouseId 必填");
        }
        int n = jdbcTemplate.update("DELETE FROM sys_user_warehouse WHERE user_id = ? AND warehouse_id = ?", userId, warehouseId);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("userId", String.valueOf(userId));
        r.put("warehouseId", String.valueOf(warehouseId));
        r.put("removed", n);
        return r;
    }

    private void requireAdmin() {
        String me = operator();
        Integer admin = count("SELECT COUNT(*) FROM sys_user u JOIN sys_user_role ur ON ur.user_id = u.id "
                + "JOIN sys_role r ON r.id = ur.role_id WHERE u.username = ? AND r.role_key = 'admin' AND r.deleted = 0 AND u.deleted = 0", me);
        if (admin == 0) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "仅管理员可维护仓库数据授权");
        }
    }

    // ==================== 通用校验 / 查询 ====================

    private Map<String, Object> requireApply(Long id) {
        Map<String, Object> a = one("SELECT * FROM wms_transfer_apply WHERE id = ? AND deleted = 0", id);
        if (a == null) throw new BusinessException(BizCode.NOT_FOUND, "调拨申请不存在：" + id);
        return a;
    }

    private Map<String, Object> requireCleanOrder(Long id) {
        Map<String, Object> o = one("SELECT * FROM wms_loc_clean_order WHERE id = ? AND deleted = 0", id);
        if (o == null) throw new BusinessException(BizCode.NOT_FOUND, "库位整理单不存在：" + id);
        return o;
    }

    private Map<String, Object> requireMerge(String mergeNo) {
        Map<String, Object> m = one("SELECT * FROM wms_pick_merge WHERE merge_no = ? AND deleted = 0", mergeNo);
        if (m == null) throw new BusinessException(BizCode.NOT_FOUND, "拣货合并单不存在：" + mergeNo);
        return m;
    }

    private Map<String, Object> requireTask(String table, String taskNo, String label) {
        Map<String, Object> t = one("SELECT * FROM " + table + " WHERE task_no = ? AND deleted = 0", taskNo);
        if (t == null) throw new BusinessException(BizCode.NOT_FOUND, label + "不存在：" + taskNo);
        return t;
    }

    private Map<String, Object> requireAvailable(Long wh, Long ownerId, Long skuId, Long loc, String batch, BigDecimal qty, String label) {
        Map<String, Object> inv = one("SELECT id, qty_on_hand, qty_locked FROM wms_inventory.wms_inventory "
                + "WHERE warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ? AND batch_no = ? AND deleted = 0 LIMIT 1",
                wh, ownerId, skuId, loc, batch == null ? "" : batch);
        if (inv == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "没有该 SKU/批次的库存");
        }
        BigDecimal avail = toDec(inv.get("qty_on_hand")).subtract(toDec(inv.get("qty_locked")));
        if (avail.compareTo(qty) < 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "可用库存不足（可用 " + plain(avail) + "，需要 " + plain(qty) + "）");
        }
        return inv;
    }

    private void requireLocationInWarehouse(Long locationId, Long warehouseId, String label) {
        if (locationId == null) throw new BusinessException(BizCode.BIZ_FAIL, label + "不能为空");
        Map<String, Object> loc = one("SELECT id, warehouse_id FROM wms_location WHERE id = ? AND deleted = 0", locationId);
        if (loc == null) {
            throw new BusinessException(BizCode.NOT_FOUND, label + "不存在：" + locationId);
        }
        if (!toLong(loc.get("warehouse_id")).equals(warehouseId)) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "不属于指定仓库：" + locationId);
        }
    }

    private void transition(String table, Long id, String expect, String next, String extraSet, Object... extraArgs) {
        StringBuilder sql = new StringBuilder("UPDATE ").append(table).append(" SET status = ? ");
        List<Object> args = new ArrayList<>();
        args.add(next);
        if (StringUtils.hasText(extraSet)) {
            sql.append(", ").append(extraSet).append(" ");
            args.addAll(Arrays.asList(extraArgs));
        }
        sql.append(", update_by = ?, update_time = NOW() WHERE id = ? AND status = ? AND deleted = 0");
        args.add(operator());
        args.add(id);
        args.add(expect);
        int n = jdbcTemplate.update(sql.toString(), args.toArray());
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "状态跃迁被拒：" + expect + " → " + next + "（单据不存在或已被其他操作处理）");
        }
    }

    private void appendOwnerScope(StringBuilder where, List<Object> args, String col, Long requested, boolean query) {
        if (requested != null) {
            if (query) ownerScopeGuard.assertQueryAllowed(requested);
            else ownerScopeGuard.assertOwnerAllowed(requested);
            where.append(" AND ").append(col).append(" = ? ");
            args.add(requested);
            return;
        }
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (").append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    private void appendWarehouseScope(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (").append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    private static String inClause(Set<Long> ids) {
        if (ids.isEmpty()) return "NULL";
        return ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private Map<String, Object> pageResult(int total, int pageNum, int pageSize, List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1 : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return 10;
        int n = Integer.parseInt(String.valueOf(v).trim());
        return Math.min(200, Math.max(1, n));
    }

    private List<String> splitCsv(Object v) {
        if (v == null) return new ArrayList<>();
        String s = String.valueOf(v);
        if (!StringUtils.hasText(s)) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (String p : s.split(",")) {
            if (StringUtils.hasText(p)) out.add(p.trim());
        }
        return out;
    }

    private int update(String sql, Object... args) {
        return jdbcTemplate.update(sql, args);
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> raw = jdbcTemplate.queryForList(sql, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object val = e.getValue();
                if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                    val = String.valueOf(val);
                }
                row.put(key, val);
            }
            out.add(row);
        }
        return out;
    }

    private static String camel(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') {
                up = true;
            } else if (up) {
                sb.append(Character.toUpperCase(c));
                up = false;
            } else {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay = StringUtils.hasText(requestId)
                ? idempotentService.beginOrReplay(requestId.trim(), action, "") : null;
        if (replay != null) {
            @SuppressWarnings("unchecked")
            T r = (T) replay;
            return r;
        }
        try {
            Map<String, Object> result = body.get();
            if (StringUtils.hasText(requestId)) {
                idempotentService.finish(requestId.trim(), result);
            }
            @SuppressWarnings("unchecked")
            T r = (T) result;
            return r;
        } catch (RuntimeException e) {
            // 本服务无 @Transactional：失败时手工释放幂等占位，保证同 requestId 可重试
            if (StringUtils.hasText(requestId)) {
                try {
                    jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", requestId.trim());
                } catch (RuntimeException ignored) {
                    // 清理失败不掩盖业务异常
                }
            }
            throw e;
        }
    }

    private static String operator() {
        String u = com.wms_warehouse.common.context.UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String trimToNull(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static BigDecimal dec(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return new BigDecimal(String.valueOf(v).trim());
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static BigDecimal toDec(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static int intOf(Object v) {
        if (v == null) return 0;
        if (v instanceof Number n) return n.intValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? 0 : Integer.parseInt(s);
    }

    private static boolean boolOf(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }

    private static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
    }
}
