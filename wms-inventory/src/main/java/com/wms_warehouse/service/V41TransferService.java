package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.dynamic.datasource.annotation.DS;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsInventory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * V4.1 F-01~F-05：仓间调拨（申请 → 审核 → 调出 → 在途 → 调入收货 / 短少差异）。
 *
 * <p>铁律（详见设计文档 §1/§3）：
 * <ol>
 *   <li>三张新表与 {@code wms_inventory}/{@code wms_inventory_txn}/{@code wms_request_log} 同在库存库，
 *       方法标 {@code @DS("inv")} + {@code @Transactional}，单库本地事务；主数据（库位/仓库/SKU/货主）
 *       以 {@code wms_warehouse.xxx} 显式 schema 只读，不切数据源、不跨库事务。</li>
 *   <li>库存变动只走 {@link InventoryCoreService}（{@code WH_TRANSFER_OUT} / {@code WH_TRANSFER_IN}），
 *       在途只记 {@code wms_transit_stock}，不进任何仓库的 {@code wms_inventory}。</li>
 *   <li>状态跃迁一律条件 UPDATE（{@code WHERE status = 期望值}）并校验影响行数 = 1。</li>
 *   <li>货主越权：读走 {@code assertQueryAllowed}（403），写走 {@code assertOwnerAllowed}（40001）。</li>
 * </ol>
 */
@DS("inv")
@Service
public class V41TransferService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Set<String> RESPONSIBLES = Set.of("CARRIER", "WAREHOUSE", "OWNER", "UNKNOWN");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== F-01 创建 / 审核 / 取消 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> create(Map<String, Object> body) {
        String requestId = str(body.get("requestId"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_CREATE", "");
            if (replay != null) {
                return replay;
            }
        }
        Long ownerId = resolveWriteOwner(body.get("ownerId"));
        Long fromWh = requireLong(body.get("fromWarehouseId"), "fromWarehouseId");
        Long toWh = requireLong(body.get("toWarehouseId"), "toWarehouseId");
        Long fromLoc = requireLong(body.get("fromLocationId"), "fromLocationId");
        Long toLoc = requireLong(body.get("toLocationId"), "toLocationId");
        Long skuId = requireLong(body.get("skuId"), "skuId");
        BigDecimal planQty = requireQty(body.get("planQty"), "planQty");

        if (fromWh.equals(toWh)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仓间调拨要求调出仓与调入仓不同（同仓搬移请走同仓移库）");
        }
        requireOwnerExists(ownerId);
        requireLocationInWarehouse(fromLoc, fromWh, "调出库位");
        requireLocationInWarehouse(toLoc, toWh, "调入库位");
        Integer skuCnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_warehouse.wms_sku WHERE id = ? AND deleted = 0", Integer.class, skuId);
        if (skuCnt == null || skuCnt == 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "SKU 不存在：" + skuId);
        }
        String batchNo = str(body.get("batchNo"));
        if (batchNo == null) {
            batchNo = "";
        }
        long id = IdWorker.getId();
        String transferNo = "WT" + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
        jdbcTemplate.update("""
                INSERT INTO wms_wh_transfer
                    (id, transfer_no, owner_id, from_warehouse_id, to_warehouse_id, from_location_id, to_location_id,
                     sku_id, batch_no, plan_qty, out_qty, in_qty, diff_qty, status, carrier, apply_reason, request_id, remark,
                     create_by, create_time, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, 0, 'CREATED', ?, ?, ?, ?, ?, NOW(), NOW(), 0)
                """, id, transferNo, ownerId, fromWh, toWh, fromLoc, toLoc, skuId, batchNo, planQty,
                trimToNull(str(body.get("carrier"))), trimToNull(str(body.get("applyReason"))),
                StringUtils.hasText(requestId) ? requestId.trim() : null, trimToNull(str(body.get("remark"))), operator());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("transferNo", transferNo);
        result.put("status", "CREATED");
        result.put("ownerId", String.valueOf(ownerId));
        result.put("planQty", planQty.stripTrailingZeros().toPlainString());
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> approve(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> t = requireTransfer(id);
        Long ownerId = toLong(t.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String transferNo = str(t.get("transfer_no"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_APPROVE", transferNo);
            if (replay != null) {
                return replay;
            }
        }
        String status = str(t.get("status"));
        if (!"CREATED".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "当前状态 " + status + " 不允许审核（仅 CREATED 可审核）");
        }
        int n = jdbcTemplate.update("""
                UPDATE wms_wh_transfer SET status = 'APPROVED', approve_by = ?, approve_at = NOW(),
                       update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND status = 'CREATED'
                """, UserContext.getUserId(), operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨单状态已变化，请刷新后重试");
        }
        Map<String, Object> result = resultOf(id, transferNo, "APPROVED");
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> cancel(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> t = requireTransfer(id);
        ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
        String transferNo = str(t.get("transfer_no"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_CANCEL", transferNo);
            if (replay != null) {
                return replay;
            }
        }
        String status = str(t.get("status"));
        if (!"CREATED".equals(status) && !"APPROVED".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "当前状态 " + status + " 不允许取消（仅 CREATED/APPROVED 可取消）");
        }
        String reason = str(body.get("reason"));
        if (!StringUtils.hasText(reason)) {
            reason = "手工取消";
        }
        int n = jdbcTemplate.update("""
                UPDATE wms_wh_transfer SET status = 'CANCELLED', close_reason = ?, closed_at = NOW(),
                       update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND status IN ('CREATED', 'APPROVED')
                """, reason.trim(), operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨单状态已变化，请刷新后重试");
        }
        Map<String, Object> result = resultOf(id, transferNo, "CANCELLED");
        result.put("closeReason", reason.trim());
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    // ==================== F-02 调拨出库 + 在途 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> out(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> t = requireTransfer(id);
        Long ownerId = toLong(t.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String transferNo = str(t.get("transfer_no"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_OUT", transferNo);
            if (replay != null) {
                return replay;
            }
        }
        String status = str(t.get("status"));
        if (!"APPROVED".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "当前状态 " + status + " 不允许调拨出库（仅 APPROVED 可出库）");
        }
        BigDecimal planQty = toDec(t.get("plan_qty"));
        Long fromWh = toLong(t.get("from_warehouse_id"));
        Long toWh = toLong(t.get("to_warehouse_id"));
        Long fromLoc = toLong(t.get("from_location_id"));
        Long toLoc = toLong(t.get("to_location_id"));
        Long skuId = toLong(t.get("sku_id"));
        String batchNo = str(t.get("batch_no")) == null ? "" : str(t.get("batch_no"));

        Map<String, Object> inv = one("""
                SELECT id, qty_on_hand, qty_allocated, qty_locked, production_date, expiry_date
                FROM wms_inventory
                WHERE warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ? AND batch_no = ? AND deleted = 0
                LIMIT 1
                """, fromWh, ownerId, skuId, fromLoc, batchNo);
        if (inv == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调出库位不存在该货主/SKU/批次的库存，无法出库");
        }
        Long invId = toLong(inv.get("id"));
        BigDecimal available = toDec(inv.get("qty_on_hand")).subtract(toDec(inv.get("qty_allocated")))
                .subtract(toDec(inv.get("qty_locked")));
        if (available.compareTo(planQty) < 0) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "调出库位可用量不足：可用 " + QtyText.plain(available) + "，需要 " + QtyText.plain(planQty));
        }
        // 库存唯一入口：条件扣减 + 写 WH_TRANSFER_OUT 流水（同事务）
        inventoryCoreService.decreaseOnHand(invId, planQty, "WH_TRANSFER_OUT", transferNo,
                "仓间调拨出库 " + fromWh + " → " + toWh);

        jdbcTemplate.update("""
                INSERT INTO wms_transit_stock
                    (id, transfer_id, transfer_no, owner_id, from_warehouse_id, to_warehouse_id, to_location_id,
                     sku_id, batch_no, production_date, expiry_date, out_qty, received_qty, diff_qty, in_transit_qty,
                     status, out_at, create_by, create_time, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 0, ?, 'IN_TRANSIT', NOW(), ?, NOW(), NOW(), 0)
                """, IdWorker.getId(), id, transferNo, ownerId, fromWh, toWh, toLoc, skuId, batchNo,
                toDate(inv.get("production_date")), toDate(inv.get("expiry_date")), planQty, planQty, operator());

        int n = jdbcTemplate.update("""
                UPDATE wms_wh_transfer SET status = 'IN_TRANSIT', out_qty = ?, out_at = NOW(), out_request_id = ?,
                       update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND status = 'APPROVED'
                """, planQty, StringUtils.hasText(requestId) ? requestId.trim() : null, operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨单状态已变化，请刷新后重试");
        }
        Map<String, Object> result = resultOf(id, transferNo, "IN_TRANSIT");
        result.put("outQty", planQty.stripTrailingZeros().toPlainString());
        result.put("inventoryId", String.valueOf(invId));
        result.put("txnNo", latestTxnNo(transferNo, "WH_TRANSFER_OUT"));
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    // ==================== F-03 调拨入库 + 在途核销 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> receive(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        BigDecimal qty = requireQty(body.get("qty"), "qty");
        Map<String, Object> t = requireTransfer(id);
        Long ownerId = toLong(t.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String transferNo = str(t.get("transfer_no"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_RECEIVE", transferNo);
            if (replay != null) {
                return replay;
            }
        }
        String status = str(t.get("status"));
        if (!"IN_TRANSIT".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "当前状态 " + status + " 不允许调拨入库（仅 IN_TRANSIT 可入库）");
        }
        Map<String, Object> transit = one(
                "SELECT * FROM wms_transit_stock WHERE transfer_id = ? AND deleted = 0 LIMIT 1", id);
        if (transit == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "在途台账不存在，无法入库");
        }
        BigDecimal inTransit = toDec(transit.get("in_transit_qty"));
        if (qty.compareTo(inTransit) > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "超收拒绝：在途仅剩 " + QtyText.plain(inTransit) + "，本次实收 " + QtyText.plain(qty));
        }
        Long toWh = toLong(t.get("to_warehouse_id"));
        Long targetLoc = body.get("toLocationId") == null ? toLong(t.get("to_location_id"))
                : toLong(body.get("toLocationId"));
        requireLocationInWarehouse(targetLoc, toWh, "调入库位");
        Long skuId = toLong(t.get("sku_id"));
        String batchNo = str(t.get("batch_no")) == null ? "" : str(t.get("batch_no"));
        InventoryKey key = new InventoryKey(toWh, ownerId, skuId, targetLoc, batchNo,
                toDate(transit.get("production_date")), toDate(transit.get("expiry_date")));
        WmsInventory inv = inventoryCoreService.increaseOnHand(key, qty, "WH_TRANSFER_IN", transferNo, "仓间调拨入库");

        // MySQL 的 SET 自左向右求值：in_transit_qty 先减，status/settled_at 判断用的是新值
        int tn = jdbcTemplate.update("""
                UPDATE wms_transit_stock
                SET received_qty = received_qty + ?, in_transit_qty = in_transit_qty - ?,
                    status = IF(in_transit_qty <= 0, 'SETTLED', 'IN_TRANSIT'),
                    settled_at = IF(in_transit_qty <= 0, NOW(), settled_at),
                    update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND in_transit_qty >= ?
                """, qty, qty, operator(), toLong(transit.get("id")), qty);
        if (tn != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "在途台账已变化，请刷新后重试");
        }
        Map<String, Object> after = one(
                "SELECT received_qty, in_transit_qty, status FROM wms_transit_stock WHERE id = ?",
                toLong(transit.get("id")));
        BigDecimal left = toDec(after.get("in_transit_qty"));
        String newStatus = left.signum() <= 0 ? "RECEIVED" : "IN_TRANSIT";
        int n = jdbcTemplate.update("""
                UPDATE wms_wh_transfer SET in_qty = in_qty + ?, in_at = NOW(), in_request_id = ?, status = ?,
                       update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND status = 'IN_TRANSIT'
                """, qty, StringUtils.hasText(requestId) ? requestId.trim() : null, newStatus, operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨单状态已变化，请刷新后重试");
        }
        Map<String, Object> result = resultOf(id, transferNo, newStatus);
        result.put("inQty", qty.stripTrailingZeros().toPlainString());
        result.put("receivedTotal", toDec(after.get("received_qty")).stripTrailingZeros().toPlainString());
        result.put("inTransitQty", left.stripTrailingZeros().toPlainString());
        result.put("transitStatus", str(after.get("status")));
        result.put("inventoryId", String.valueOf(inv.getId()));
        result.put("txnNo", latestTxnNo(transferNo, "WH_TRANSFER_IN"));
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    // ==================== F-04 短少确认 / 差异处理 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> shortage(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> t = requireTransfer(id);
        Long ownerId = toLong(t.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String transferNo = str(t.get("transfer_no"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_SHORTAGE", transferNo);
            if (replay != null) {
                return replay;
            }
        }
        String status = str(t.get("status"));
        if (!"IN_TRANSIT".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "当前状态 " + status + " 不允许短少确认（仅 IN_TRANSIT 可确认短少）");
        }
        // 一次性把余量全部记为短少；重复/并发确认只有一次成功
        int tn = jdbcTemplate.update("""
                UPDATE wms_transit_stock
                SET diff_qty = diff_qty + in_transit_qty, in_transit_qty = 0, status = 'SETTLED',
                    settled_at = NOW(), update_by = ?, update_time = NOW()
                WHERE transfer_id = ? AND deleted = 0 AND in_transit_qty > 0
                """, operator(), id);
        if (tn != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前无在途余量可确认短少（可能已确认或已收货完毕）");
        }
        Map<String, Object> transit = one(
                "SELECT * FROM wms_transit_stock WHERE transfer_id = ? AND deleted = 0 LIMIT 1", id);
        BigDecimal diffQty = toDec(transit.get("diff_qty"));
        long diffId = IdWorker.getId();
        String diffNo = "TD" + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
        String responsible = normalizeResponsible(body.get("responsible"), true);
        jdbcTemplate.update("""
                INSERT INTO wms_transfer_diff
                    (id, diff_no, transfer_id, transfer_no, owner_id, from_warehouse_id, to_warehouse_id,
                     sku_id, batch_no, diff_type, diff_qty, responsible, resolution, status,
                     create_by, create_time, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'SHORTAGE', ?, ?, ?, 'PENDING', ?, NOW(), NOW(), 0)
                """, diffId, diffNo, id, transferNo, ownerId, toLong(t.get("from_warehouse_id")),
                toLong(t.get("to_warehouse_id")), toLong(t.get("sku_id")),
                str(t.get("batch_no")) == null ? "" : str(t.get("batch_no")), diffQty,
                responsible, trimToNull(str(body.get("resolution"))), operator());
        int n = jdbcTemplate.update("""
                UPDATE wms_wh_transfer SET diff_qty = ?, status = 'DIFF_PENDING', update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND status = 'IN_TRANSIT'
                """, diffQty, operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨单状态已变化，请刷新后重试");
        }
        Map<String, Object> result = resultOf(id, transferNo, "DIFF_PENDING");
        result.put("diffId", String.valueOf(diffId));
        result.put("diffNo", diffNo);
        result.put("diffQty", diffQty.stripTrailingZeros().toPlainString());
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> resolve(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> t = requireTransfer(id);
        ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
        String transferNo = str(t.get("transfer_no"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "WH_TRANSFER_RESOLVE", transferNo);
            if (replay != null) {
                return replay;
            }
        }
        String status = str(t.get("status"));
        if (!"DIFF_PENDING".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "当前状态 " + status + " 不允许处理差异（仅 DIFF_PENDING 可处理）");
        }
        String resolution = str(body.get("resolution"));
        if (!StringUtils.hasText(resolution)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "处理说明不能为空");
        }
        String responsible = normalizeResponsible(body.get("responsible"), false);
        int dn = jdbcTemplate.update("""
                UPDATE wms_transfer_diff SET status = 'RESOLVED', responsible = ?, resolution = ?,
                       resolved_by = ?, resolved_at = NOW(), update_by = ?, update_time = NOW()
                WHERE transfer_id = ? AND deleted = 0 AND status = 'PENDING'
                """, responsible, resolution.trim(), UserContext.getUserId(), operator(), id);
        if (dn != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "差异单不存在或已处理，请刷新后重试");
        }
        int n = jdbcTemplate.update("""
                UPDATE wms_wh_transfer SET status = 'CLOSED', close_reason = ?, closed_at = NOW(),
                       update_by = ?, update_time = NOW()
                WHERE id = ? AND deleted = 0 AND status = 'DIFF_PENDING'
                """, resolution.trim(), operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调拨单状态已变化，请刷新后重试");
        }
        Map<String, Object> diff = one(
                "SELECT id FROM wms_transfer_diff WHERE transfer_id = ? AND deleted = 0 LIMIT 1", id);
        Map<String, Object> result = resultOf(id, transferNo, "CLOSED");
        result.put("diffId", diff == null ? null : String.valueOf(toLong(diff.get("id"))));
        result.put("diffStatus", "RESOLVED");
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    // ==================== F-05 查询 ====================

    public Map<String, Object> page(Map<String, Object> body) {
        int pageNum = Math.max(1, intOf(body.get("pageNum"), 1));
        int pageSize = Math.min(200, Math.max(1, intOf(body.get("pageSize"), 20)));
        StringBuilder where = new StringBuilder(" WHERE t.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "t", body.get("ownerId"));
        if (StringUtils.hasText(str(body.get("status")))) {
            where.append(" AND t.status = ? ");
            args.add(str(body.get("status")).trim());
        }
        if (body.get("fromWarehouseId") != null) {
            where.append(" AND t.from_warehouse_id = ? ");
            args.add(toLong(body.get("fromWarehouseId")));
        }
        if (body.get("toWarehouseId") != null) {
            where.append(" AND t.to_warehouse_id = ? ");
            args.add(toLong(body.get("toWarehouseId")));
        }
        if (body.get("skuId") != null) {
            where.append(" AND t.sku_id = ? ");
            args.add(toLong(body.get("skuId")));
        }
        if (StringUtils.hasText(str(body.get("transferNo")))) {
            where.append(" AND t.transfer_no LIKE ? ");
            args.add("%" + str(body.get("transferNo")).trim() + "%");
        }
        if (StringUtils.hasText(str(body.get("startDate")))) {
            where.append(" AND t.create_time >= ? ");
            args.add(str(body.get("startDate")).trim() + " 00:00:00");
        }
        if (StringUtils.hasText(str(body.get("endDate")))) {
            where.append(" AND t.create_time <= ? ");
            args.add(str(body.get("endDate")).trim() + " 23:59:59");
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_wh_transfer t" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(TRANSFER_SELECT + where
                + " ORDER BY t.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            records.add(camel(r));
        }
        return pageOf(records, total);
    }

    public Map<String, Object> detail(Long id) {
        Map<String, Object> t = one(TRANSFER_SELECT + " WHERE t.id = ? AND t.deleted = 0 LIMIT 1", id);
        if (t == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "调拨单不存在：" + id);
        }
        ownerScopeGuard.assertQueryAllowed(toLong(t.get("owner_id")));
        Map<String, Object> out = camel(t);
        Map<String, Object> transit = one("SELECT * FROM wms_transit_stock WHERE transfer_id = ? AND deleted = 0 LIMIT 1", id);
        Map<String, Object> diff = one("SELECT * FROM wms_transfer_diff WHERE transfer_id = ? AND deleted = 0 LIMIT 1", id);
        out.put("transit", transit == null ? null : camel(transit));
        out.put("diff", diff == null ? null : camel(diff));
        return out;
    }

    public Map<String, Object> transitPage(Map<String, Object> body) {
        int pageNum = Math.max(1, intOf(body.get("pageNum"), 1));
        int pageSize = Math.min(200, Math.max(1, intOf(body.get("pageSize"), 20)));
        boolean onlyInTransit = body.get("onlyInTransit") == null
                || !"false".equalsIgnoreCase(String.valueOf(body.get("onlyInTransit")));
        StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 ");
        if (onlyInTransit) {
            where.append(" AND s.in_transit_qty > 0 ");
        }
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "s", body.get("ownerId"));
        if (body.get("fromWarehouseId") != null) {
            where.append(" AND s.from_warehouse_id = ? ");
            args.add(toLong(body.get("fromWarehouseId")));
        }
        if (body.get("toWarehouseId") != null) {
            where.append(" AND s.to_warehouse_id = ? ");
            args.add(toLong(body.get("toWarehouseId")));
        }
        if (body.get("skuId") != null) {
            where.append(" AND s.sku_id = ? ");
            args.add(toLong(body.get("skuId")));
        }
        if (StringUtils.hasText(str(body.get("batchNo")))) {
            where.append(" AND s.batch_no LIKE ? ");
            args.add("%" + str(body.get("batchNo")).trim() + "%");
        }
        if (StringUtils.hasText(str(body.get("status")))) {
            where.append(" AND s.status = ? ");
            args.add(str(body.get("status")).trim());
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_transit_stock s" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT s.*, o.owner_name, fw.warehouse_name AS from_warehouse_name, tw.warehouse_name AS to_warehouse_name,
                       tl.location_code AS to_location_code, sk.sku_code, sk.sku_name
                FROM wms_transit_stock s
                LEFT JOIN wms_warehouse.wms_owner o ON o.id = s.owner_id
                LEFT JOIN wms_warehouse.wms_warehouse fw ON fw.id = s.from_warehouse_id
                LEFT JOIN wms_warehouse.wms_warehouse tw ON tw.id = s.to_warehouse_id
                LEFT JOIN wms_warehouse.wms_location tl ON tl.id = s.to_location_id
                LEFT JOIN wms_warehouse.wms_sku sk ON sk.id = s.sku_id
                """ + where + " ORDER BY s.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            records.add(camel(r));
        }
        return pageOf(records, total);
    }

    public Map<String, Object> transitSummary(Map<String, Object> ownerIdParam) {
        StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 AND s.in_transit_qty > 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "s", ownerIdParam == null ? null : ownerIdParam.get("ownerId"));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT s.owner_id, o.owner_name, s.from_warehouse_id, fw.warehouse_name AS from_warehouse_name,
                       s.to_warehouse_id, tw.warehouse_name AS to_warehouse_name,
                       COUNT(*) AS transfer_count, SUM(s.in_transit_qty) AS in_transit_qty
                FROM wms_transit_stock s
                LEFT JOIN wms_warehouse.wms_owner o ON o.id = s.owner_id
                LEFT JOIN wms_warehouse.wms_warehouse fw ON fw.id = s.from_warehouse_id
                LEFT JOIN wms_warehouse.wms_warehouse tw ON tw.id = s.to_warehouse_id
                """ + where + " GROUP BY s.owner_id, o.owner_name, s.from_warehouse_id, fw.warehouse_name, "
                + "s.to_warehouse_id, tw.warehouse_name ORDER BY in_transit_qty DESC", args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = camel(r);
            BigDecimal q = toDec(r.get("in_transit_qty"));
            total = total.add(q);
            m.put("inTransitQty", q.stripTrailingZeros().toPlainString());
            out.add(m);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", out);
        result.put("totalInTransit", total.stripTrailingZeros().toPlainString());
        return result;
    }

    public Map<String, Object> diffPage(Map<String, Object> body) {
        int pageNum = Math.max(1, intOf(body.get("pageNum"), 1));
        int pageSize = Math.min(200, Math.max(1, intOf(body.get("pageSize"), 20)));
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "d", body.get("ownerId"));
        if (StringUtils.hasText(str(body.get("status")))) {
            where.append(" AND d.status = ? ");
            args.add(str(body.get("status")).trim());
        }
        if (StringUtils.hasText(str(body.get("transferNo")))) {
            where.append(" AND d.transfer_no LIKE ? ");
            args.add("%" + str(body.get("transferNo")).trim() + "%");
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_transfer_diff d" + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT d.*, o.owner_name, fw.warehouse_name AS from_warehouse_name, tw.warehouse_name AS to_warehouse_name,
                       sk.sku_code, sk.sku_name
                FROM wms_transfer_diff d
                LEFT JOIN wms_warehouse.wms_owner o ON o.id = d.owner_id
                LEFT JOIN wms_warehouse.wms_warehouse fw ON fw.id = d.from_warehouse_id
                LEFT JOIN wms_warehouse.wms_warehouse tw ON tw.id = d.to_warehouse_id
                LEFT JOIN wms_warehouse.wms_sku sk ON sk.id = d.sku_id
                """ + where + " ORDER BY d.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            records.add(camel(r));
        }
        return pageOf(records, total);
    }

    /** 表单下拉数据：货主按授权范围收窄；仓库/库位/SKU 取启用中的主数据。 */
    public Map<String, Object> meta() {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners;
        if (allowed == null) {
            owners = jdbcTemplate.queryForList(
                    "SELECT id, owner_code, owner_name FROM wms_warehouse.wms_owner WHERE deleted = 0 ORDER BY id");
        } else if (allowed.isEmpty()) {
            owners = List.of();
        } else {
            String ph = String.join(",", Collections.nCopies(allowed.size(), "?"));
            owners = jdbcTemplate.queryForList(
                    "SELECT id, owner_code, owner_name FROM wms_warehouse.wms_owner WHERE deleted = 0 AND id IN ("
                            + ph + ") ORDER BY id", allowed.toArray());
        }
        List<Map<String, Object>> warehouses = jdbcTemplate.queryForList(
                "SELECT id, warehouse_code, warehouse_name FROM wms_warehouse.wms_warehouse "
                        + "WHERE deleted = 0 AND status = 1 ORDER BY id");
        List<Map<String, Object>> locations = jdbcTemplate.queryForList(
                "SELECT id, warehouse_id, location_code FROM wms_warehouse.wms_location "
                        + "WHERE deleted = 0 AND status = 1 ORDER BY warehouse_id, id");
        List<Map<String, Object>> skus = jdbcTemplate.queryForList(
                "SELECT id, sku_code, sku_name, is_batch FROM wms_warehouse.wms_sku WHERE deleted = 0 ORDER BY id");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("owners", camelList(owners));
        out.put("warehouses", camelList(warehouses));
        out.put("locations", camelList(locations));
        out.put("skus", camelList(skus));
        return out;
    }

    // ==================== 内部工具 ====================

    private static final String TRANSFER_SELECT = """
            SELECT t.*, o.owner_name, fw.warehouse_name AS from_warehouse_name, tw.warehouse_name AS to_warehouse_name,
                   fl.location_code AS from_location_code, tl.location_code AS to_location_code,
                   sk.sku_code, sk.sku_name
            FROM wms_wh_transfer t
            LEFT JOIN wms_warehouse.wms_owner o ON o.id = t.owner_id
            LEFT JOIN wms_warehouse.wms_warehouse fw ON fw.id = t.from_warehouse_id
            LEFT JOIN wms_warehouse.wms_warehouse tw ON tw.id = t.to_warehouse_id
            LEFT JOIN wms_warehouse.wms_location fl ON fl.id = t.from_location_id
            LEFT JOIN wms_warehouse.wms_location tl ON tl.id = t.to_location_id
            LEFT JOIN wms_warehouse.wms_sku sk ON sk.id = t.sku_id
            """;

    private Map<String, Object> requireTransfer(Long id) {
        Map<String, Object> t = one("SELECT * FROM wms_wh_transfer WHERE id = ? AND deleted = 0 LIMIT 1", id);
        if (t == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "调拨单不存在：" + id);
        }
        return t;
    }

    /** 写操作确定货主：超管必须显式指定；非超管缺省取唯一授权货主，显式他人 → 40001 */
    private Long resolveWriteOwner(Object raw) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        Long ownerId = raw == null ? null : toLong(raw);
        if (allowed == null) {
            if (ownerId == null) {
                throw new BusinessException(BizCode.FIELD_READONLY, "ownerId 必填");
            }
            return ownerId;
        }
        if (ownerId == null) {
            if (allowed.size() == 1) {
                return allowed.iterator().next();
            }
            throw new BusinessException(BizCode.FIELD_READONLY, "无法确定货主归属，请显式指定 ownerId");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        return ownerId;
    }

    private void requireOwnerExists(Long ownerId) {
        Integer c = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_warehouse.wms_owner WHERE id = ? AND deleted = 0", Integer.class, ownerId);
        if (c == null || c == 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "货主不存在：" + ownerId);
        }
    }

    private void requireLocationInWarehouse(Long locationId, Long warehouseId, String label) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, warehouse_id, status FROM wms_warehouse.wms_location WHERE id = ? AND deleted = 0",
                locationId);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "不存在：" + locationId);
        }
        Map<String, Object> row = rows.get(0);
        if (toLong(row.get("warehouse_id")) == null || !toLong(row.get("warehouse_id")).equals(warehouseId)) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "不属于对应仓库");
        }
        if (toInt(row.get("status")) != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "已停用：" + locationId);
        }
    }

    private String normalizeResponsible(Object raw, boolean allowNull) {
        String v = raw == null ? null : String.valueOf(raw).trim().toUpperCase();
        if (!StringUtils.hasText(v)) {
            if (allowNull) {
                return null;
            }
            throw new BusinessException(BizCode.FIELD_READONLY, "责任方不能为空（CARRIER/WAREHOUSE/OWNER/UNKNOWN）");
        }
        if (!RESPONSIBLES.contains(v)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "责任方仅支持 CARRIER/WAREHOUSE/OWNER/UNKNOWN");
        }
        return v;
    }

    private void appendOwnerCond(StringBuilder where, List<Object> args, String alias, Object ownerIdRaw) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) {
            if (ownerIdRaw != null) {
                where.append(" AND ").append(alias).append(".owner_id = ? ");
                args.add(toLong(ownerIdRaw));
            }
            return;
        }
        if (ownerIdRaw != null) {
            Long ownerId = toLong(ownerIdRaw);
            ownerScopeGuard.assertQueryAllowed(ownerId); // 越权读 → 403
            where.append(" AND ").append(alias).append(".owner_id = ? ");
            args.add(ownerId);
            return;
        }
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(alias).append(".owner_id IN (")
                .append(String.join(",", Collections.nCopies(allowed.size(), "?"))).append(") ");
        args.addAll(allowed);
    }

    private Map<String, Object> resultOf(Long id, String transferNo, String status) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", String.valueOf(id));
        m.put("transferNo", transferNo);
        m.put("status", status);
        return m;
    }

    private String latestTxnNo(String transferNo, String txnType) {
        List<String> txns = jdbcTemplate.queryForList(
                "SELECT txn_no FROM wms_inventory_txn WHERE ref_order_no = ? AND txn_type = ? ORDER BY id DESC LIMIT 1",
                String.class, transferNo, txnType);
        return txns.isEmpty() ? null : txns.get(0);
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> pageOf(List<Map<String, Object>> records, Integer total) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        return out;
    }

    private List<Map<String, Object>> camelList(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(camel(r));
        }
        return out;
    }

    /** 数据库行 → 前端 camelCase；id/xxx_id 转字符串（雪花号防 JS 精度丢失）；时间戳格式化 */
    private Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            String k = snakeToCamel(e.getKey());
            Object v = e.getValue();
            if (v instanceof Timestamp ts) {
                v = ts.toLocalDateTime().format(TIME_FMT);
            } else if (v instanceof java.sql.Date d) {
                v = d.toLocalDate().toString();
            } else if (v instanceof LocalDateTime ldt) {
                v = ldt.format(TIME_FMT);
            } else if (v != null && (k.equals("id") || k.endsWith("Id"))) {
                v = String.valueOf(v);
            }
            out.put(k, v);
        }
        return out;
    }

    private static String snakeToCamel(String s) {
        if (s == null || !s.contains("_")) {
            return s;
        }
        StringBuilder sb = new StringBuilder();
        boolean upper = false;
        for (char c : s.toCharArray()) {
            if (c == '_') {
                upper = true;
            } else if (upper) {
                sb.append(Character.toUpperCase(c));
                upper = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static Integer toInt(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Integer.valueOf(s);
    }

    private static int intOf(Object v, int def) {
        Integer i = toInt(v);
        return i == null ? def : i;
    }

    private static BigDecimal toDec(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v instanceof BigDecimal b) {
            return b;
        }
        return new BigDecimal(String.valueOf(v).trim());
    }

    private static LocalDate toDate(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof LocalDate ld) {
            return ld;
        }
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt.toLocalDate();
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : LocalDate.parse(s.length() > 10 ? s.substring(0, 10) : s);
    }

    private static Long requireLong(Object v, String field) {
        Long n = toLong(v);
        if (n == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, field + " 不能为空");
        }
        return n;
    }

    private static BigDecimal requireQty(Object v, String field) {
        BigDecimal q;
        try {
            q = v == null ? null : new BigDecimal(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.FIELD_READONLY, field + " 必须是数字");
        }
        if (q == null || q.signum() <= 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, field + " 必须大于 0");
        }
        return q;
    }

    /** 数量文本：去掉无意义的尾零（8.0000 → 8），仅用于提示文案与返回串 */
    private static final class QtyText {
        static String plain(BigDecimal v) {
            return v == null ? "0" : v.stripTrailingZeros().toPlainString();
        }
    }
}
