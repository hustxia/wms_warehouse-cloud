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
 * V5.1 F-01~F-10：退货与逆向物流闭环（预约 → 收货 → 质检 → 分流上架 → 报废/换货 → 追溯/原因码）。
 *
 * <p>铁律（详见设计文档 §1）：
 * <ol>
 *   <li>四张新表与 {@code wms_inventory}/{@code wms_inventory_txn}/{@code wms_request_log} 同在库存库，
 *       方法标 {@code @DS("inv")} + {@code @Transactional}，单库本地事务；主数据以
 *       {@code wms_warehouse.xxx} 显式 schema 只读，不跨库事务。</li>
 *   <li>库存变动只走 {@link InventoryCoreService}：上架 {@code RETURN_IN}；不良品/待报废附加
 *       {@code QC_FAIL} 冻结；报废先 {@code UNLOCK} 再 {@code SCRAP_OUT}；换货 {@code EXCHANGE_OUT}。</li>
 *   <li>状态跃迁一律条件 UPDATE（{@code WHERE id = ? AND status = 期望值}）并校验影响行数 = 1。</li>
 *   <li>货主越权：读走 {@code assertQueryAllowed}（403），写走 {@code assertOwnerAllowed}（40001）。</li>
 * </ol>
 */
@DS("inv")
@Service
public class V51ReturnService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    private static final Set<String> RETURN_TYPES = Set.of("CUSTOMER_RETURN", "SUPPLIER_RETURN", "EXCHANGE");
    private static final Set<String> QC_RESULTS = Set.of("GOOD", "DAMAGED", "SCRAP");
    private static final Set<String> DISPOSAL_TYPES = Set.of("SCRAP", "EXCHANGE");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== F-01 元数据 ====================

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
                "SELECT id, warehouse_id, location_code, location_type FROM wms_warehouse.wms_location "
                        + "WHERE deleted = 0 AND status = 1 ORDER BY warehouse_id, id");
        List<Map<String, Object>> skus = jdbcTemplate.queryForList(
                "SELECT id, sku_code, sku_name, is_batch FROM wms_warehouse.wms_sku WHERE deleted = 0 ORDER BY id");
        List<Map<String, Object>> reasons = jdbcTemplate.queryForList(
                "SELECT reason_code, reason_name, category FROM wms_return_reason "
                        + "WHERE deleted = 0 AND enabled = 1 ORDER BY id");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("owners", camelList(owners));
        out.put("warehouses", camelList(warehouses));
        out.put("locations", camelList(locations));
        out.put("skus", camelList(skus));
        out.put("reasons", camelList(reasons));
        return out;
    }

    // ==================== F-02 / F-03 退货预约 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> requestCreate(Map<String, Object> body) {
        String requestId = str(body.get("requestId"));
        if (StringUtils.hasText(requestId)) {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "RETURN_REQUEST_CREATE", "");
            if (replay != null) {
                return replay;
            }
        }
        Long ownerId = resolveWriteOwner(body.get("ownerId"));
        String sourceOrderNo = requireText(body.get("sourceOrderNo"), "sourceOrderNo");
        String returnType = str(body.get("returnType"));
        if (!StringUtils.hasText(returnType)) {
            returnType = "CUSTOMER_RETURN";
        }
        if (!RETURN_TYPES.contains(returnType)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "returnType 仅支持 CUSTOMER_RETURN/SUPPLIER_RETURN/EXCHANGE");
        }
        Long warehouseId = requireLong(body.get("warehouseId"), "warehouseId");
        Long skuId = requireLong(body.get("skuId"), "skuId");
        BigDecimal planQty = requireQty(body.get("planQty"), "planQty");
        String reasonCode = requireText(body.get("reasonCode"), "reasonCode");

        requireOwnerExists(ownerId);
        requireMasterExists("wms_warehouse.wms_warehouse", warehouseId, "仓库");
        requireMasterExists("wms_warehouse.wms_sku", skuId, "SKU");
        requireReasonExists(reasonCode);

        String batchNo = str(body.get("batchNo")) == null ? "" : str(body.get("batchNo"));
        long id = IdWorker.getId();
        String rmaNo = "RMA" + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
        jdbcTemplate.update("""
                INSERT INTO wms_return_request
                    (id, rma_no, owner_id, source_order_no, return_type, warehouse_id, sku_id, batch_no,
                     plan_qty, reason_code, reason_note, expected_at, status, request_id, remark,
                     create_by, create_time, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, ?, ?, NOW(), NOW(), 0)
                """, id, rmaNo, ownerId, sourceOrderNo, returnType, warehouseId, skuId, batchNo,
                planQty, reasonCode, trimToNull(str(body.get("reasonNote"))), toSqlTimestamp(body.get("expectedAt")),
                StringUtils.hasText(requestId) ? requestId.trim() : null, trimToNull(str(body.get("remark"))), operator());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("rmaNo", rmaNo);
        result.put("status", "CREATED");
        result.put("ownerId", String.valueOf(ownerId));
        result.put("planQty", plain(planQty));
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId, result);
        }
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> requestApprove(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_REQUEST_APPROVE");
        if (replay != null) return replay;
        Map<String, Object> r = requireRequest(id);
        ownerScopeGuard.assertOwnerAllowed(toLong(r.get("owner_id")));
        transition("wms_return_request", id, "CREATED", "APPROVED",
                "approve_by = ?, approve_at = NOW()", operator());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("rmaNo", r.get("rma_no"));
        result.put("status", "APPROVED");
        finishReplay(requestId, result);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> requestReject(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String closeReason = requireText(body.get("closeReason"), "closeReason");
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_REQUEST_REJECT");
        if (replay != null) return replay;
        Map<String, Object> r = requireRequest(id);
        ownerScopeGuard.assertOwnerAllowed(toLong(r.get("owner_id")));
        transition("wms_return_request", id, "CREATED", "REJECTED",
                "approve_by = ?, approve_at = NOW(), close_reason = ?", operator(), closeReason);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("rmaNo", r.get("rma_no"));
        result.put("status", "REJECTED");
        finishReplay(requestId, result);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> requestCancel(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String closeReason = str(body.get("closeReason"));
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_REQUEST_CANCEL");
        if (replay != null) return replay;
        Map<String, Object> r = requireRequest(id);
        ownerScopeGuard.assertOwnerAllowed(toLong(r.get("owner_id")));
        String status = String.valueOf(r.get("status"));
        if (!"CREATED".equals(status) && !"APPROVED".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + status);
        }
        transition("wms_return_request", id, status, "CANCELLED",
                "close_reason = ?", StringUtils.hasText(closeReason) ? closeReason.trim() : "用户取消");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("rmaNo", r.get("rma_no"));
        result.put("status", "CANCELLED");
        finishReplay(requestId, result);
        return result;
    }

    public Map<String, Object> requestPage(Map<String, Object> body) {
        int pageNum = intOf(body.get("pageNum"), 1);
        int pageSize = Math.min(intOf(body.get("pageSize"), 20), 200);
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "r", body.get("ownerId"));
        if (StringUtils.hasText(str(body.get("rmaNo")))) {
            where.append(" AND r.rma_no LIKE ? ");
            args.add("%" + str(body.get("rmaNo")).trim() + "%");
        }
        if (StringUtils.hasText(str(body.get("sourceOrderNo")))) {
            where.append(" AND r.source_order_no = ? ");
            args.add(str(body.get("sourceOrderNo")).trim());
        }
        if (StringUtils.hasText(str(body.get("status")))) {
            where.append(" AND r.status = ? ");
            args.add(str(body.get("status")).trim());
        }
        if (StringUtils.hasText(str(body.get("returnType")))) {
            where.append(" AND r.return_type = ? ");
            args.add(str(body.get("returnType")).trim());
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_return_request r " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT r.*, o.owner_name, w.warehouse_name, sk.sku_code, sk.sku_name, rs.reason_name
                FROM wms_return_request r
                LEFT JOIN wms_warehouse.wms_owner o ON o.id = r.owner_id
                LEFT JOIN wms_warehouse.wms_warehouse w ON w.id = r.warehouse_id
                LEFT JOIN wms_warehouse.wms_sku sk ON sk.id = r.sku_id
                LEFT JOIN wms_return_reason rs ON rs.reason_code = r.reason_code
                """ + where + " ORDER BY r.id DESC LIMIT ?, ?", pageArgs.toArray());
        return pageOf(camelList(rows), total == null ? 0 : total, pageNum, pageSize);
    }

    public Map<String, Object> requestDetail(Long id) {
        Map<String, Object> r = requireRequest(id);
        ownerScopeGuard.assertQueryAllowed(toLong(r.get("owner_id")));
        return camel(r);
    }

    // ==================== F-04 / F-05 / F-06 退货收货、质检与上架 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> receiptCreate(Map<String, Object> body) {
        String rmaNo = requireText(body.get("rmaNo"), "rmaNo");
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_RECEIPT_CREATE");
        if (replay != null) return replay;

        Map<String, Object> r = one("SELECT * FROM wms_return_request WHERE rma_no = ? AND deleted = 0 LIMIT 1", rmaNo);
        if (r == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "退货预约单不存在：" + rmaNo);
        }
        Long ownerId = toLong(r.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        if (!"APPROVED".equals(String.valueOf(r.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "预约单状态不允许收货：" + r.get("status"));
        }
        BigDecimal receivedQty = requireQty(body.get("receivedQty"), "receivedQty");
        BigDecimal planQty = toDec(r.get("plan_qty"));
        if (receivedQty.compareTo(planQty) > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "实收数量不能超过计划数量 " + plain(planQty));
        }
        Long warehouseId = toLong(r.get("warehouse_id"));
        Long goodLoc = body.get("goodLocationId") == null ? null : toLong(body.get("goodLocationId"));
        Long badLoc = body.get("badLocationId") == null ? null : toLong(body.get("badLocationId"));
        if (goodLoc != null) requireLocationInWarehouse(goodLoc, warehouseId, "良品库位");
        if (badLoc != null) requireLocationInWarehouse(badLoc, warehouseId, "不良品库位");

        long id = IdWorker.getId();
        String receiptNo = "RR" + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
        jdbcTemplate.update("""
                INSERT INTO wms_return_receipt
                    (id, receipt_no, rma_id, rma_no, owner_id, source_order_no, warehouse_id, sku_id, batch_no,
                     plan_qty, received_qty, reason_code, good_location_id, bad_location_id, qc_result, status,
                     remark, create_by, create_time, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 'RECEIVED', ?, ?, NOW(), NOW(), 0)
                """, id, receiptNo, toLong(r.get("id")), rmaNo, ownerId, r.get("source_order_no"),
                warehouseId, toLong(r.get("sku_id")), r.get("batch_no"), planQty, receivedQty,
                r.get("reason_code"), goodLoc, badLoc, trimToNull(str(body.get("remark"))), operator());
        transition("wms_return_request", toLong(r.get("id")), "APPROVED", "RECEIVED",
                "update_time = NOW()");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("receiptNo", receiptNo);
        result.put("rmaNo", rmaNo);
        result.put("status", "RECEIVED");
        result.put("ownerId", String.valueOf(ownerId));
        result.put("receivedQty", plain(receivedQty));
        finishReplay(requestId, result);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> receiptQc(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String qcResult = requireText(body.get("qcResult"), "qcResult");
        if (!QC_RESULTS.contains(qcResult)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "qcResult 仅支持 GOOD/DAMAGED/SCRAP");
        }
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_RECEIPT_QC");
        if (replay != null) return replay;
        Map<String, Object> rr = requireReceipt(id);
        ownerScopeGuard.assertOwnerAllowed(toLong(rr.get("owner_id")));
        transition("wms_return_receipt", id, "RECEIVED", "QC_DONE",
                "qc_result = ?, qc_note = ?, qc_by = ?, qc_at = NOW()",
                qcResult, trimToNull(str(body.get("qcNote"))), operator());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("receiptNo", rr.get("receipt_no"));
        result.put("qcResult", qcResult);
        result.put("disposition", "PUTAWAY");
        result.put("status", "QC_DONE");
        finishReplay(requestId, result);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> receiptPutaway(Map<String, Object> body) {
        Long id = requireLong(body.get("id"), "id");
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_RECEIPT_PUTAWAY");
        if (replay != null) return replay;
        Map<String, Object> rr = requireReceipt(id);
        Long ownerId = toLong(rr.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        if (!"QC_DONE".equals(String.valueOf(rr.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许上架：" + rr.get("status"));
        }
        String qcResult = String.valueOf(rr.get("qc_result"));
        boolean good = "GOOD".equals(qcResult);
        Long locationId = toLong(good ? rr.get("good_location_id") : rr.get("bad_location_id"));
        if (locationId == null) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    good ? "良品库位未指定，请重新登记收货" : "不良品/待报废库位未指定，请重新登记收货");
        }
        requireLocationInWarehouse(locationId, toLong(rr.get("warehouse_id")), "上架库位");
        BigDecimal qty = toDec(rr.get("received_qty"));
        String receiptNo = String.valueOf(rr.get("receipt_no"));
        String batchNo = rr.get("batch_no") == null ? "" : String.valueOf(rr.get("batch_no"));
        InventoryKey key = new InventoryKey(toLong(rr.get("warehouse_id")), ownerId,
                toLong(rr.get("sku_id")), locationId, batchNo, null, null);
        WmsInventory inv = inventoryCoreService.increaseOnHand(key, qty, "RETURN_IN", receiptNo,
                "退货质检(" + qcResult + ")分流上架");
        if (!good) {
            inventoryCoreService.lock(inv.getId(), qty, "QC_FAIL", receiptNo);
        }
        transition("wms_return_receipt", id, "QC_DONE", "PUTAWAY",
                "inventory_id = ?, putaway_qty = ?, putaway_at = NOW()", inv.getId(), qty);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("receiptNo", receiptNo);
        result.put("inventoryId", String.valueOf(inv.getId()));
        result.put("locationId", String.valueOf(locationId));
        result.put("putawayQty", plain(qty));
        result.put("lockedQty", good ? "0" : plain(qty));
        result.put("status", "PUTAWAY");
        finishReplay(requestId, result);
        return result;
    }

    public Map<String, Object> receiptPage(Map<String, Object> body) {
        int pageNum = intOf(body.get("pageNum"), 1);
        int pageSize = Math.min(intOf(body.get("pageSize"), 20), 200);
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "r", body.get("ownerId"));
        if (StringUtils.hasText(str(body.get("receiptNo")))) {
            where.append(" AND r.receipt_no LIKE ? ");
            args.add("%" + str(body.get("receiptNo")).trim() + "%");
        }
        if (StringUtils.hasText(str(body.get("rmaNo")))) {
            where.append(" AND r.rma_no = ? ");
            args.add(str(body.get("rmaNo")).trim());
        }
        if (StringUtils.hasText(str(body.get("status")))) {
            where.append(" AND r.status = ? ");
            args.add(str(body.get("status")).trim());
        }
        if (StringUtils.hasText(str(body.get("qcResult")))) {
            where.append(" AND r.qc_result = ? ");
            args.add(str(body.get("qcResult")).trim());
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_return_receipt r " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT r.*, o.owner_name, w.warehouse_name, sk.sku_code, sk.sku_name,
                       gl.location_code AS good_location_code, bl.location_code AS bad_location_code,
                       rs.reason_name
                FROM wms_return_receipt r
                LEFT JOIN wms_warehouse.wms_owner o ON o.id = r.owner_id
                LEFT JOIN wms_warehouse.wms_warehouse w ON w.id = r.warehouse_id
                LEFT JOIN wms_warehouse.wms_sku sk ON sk.id = r.sku_id
                LEFT JOIN wms_warehouse.wms_location gl ON gl.id = r.good_location_id
                LEFT JOIN wms_warehouse.wms_location bl ON bl.id = r.bad_location_id
                LEFT JOIN wms_return_reason rs ON rs.reason_code = r.reason_code
                """ + where + " ORDER BY r.id DESC LIMIT ?, ?", pageArgs.toArray());
        return pageOf(camelList(rows), total == null ? 0 : total, pageNum, pageSize);
    }

    public Map<String, Object> receiptDetail(Long id) {
        Map<String, Object> rr = requireReceipt(id);
        ownerScopeGuard.assertQueryAllowed(toLong(rr.get("owner_id")));
        return camel(rr);
    }

    // ==================== F-07 / F-08 报废与换货处置 ====================

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> disposalCreate(Map<String, Object> body) {
        Long receiptId = requireLong(body.get("receiptId"), "receiptId");
        String disposalType = requireText(body.get("disposalType"), "disposalType");
        if (!DISPOSAL_TYPES.contains(disposalType)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "disposalType 仅支持 SCRAP/EXCHANGE");
        }
        String requestId = str(body.get("requestId"));
        Map<String, Object> replay = beginReplay(requestId, "RETURN_DISPOSAL_CREATE");
        if (replay != null) return replay;

        Map<String, Object> rr = requireReceipt(receiptId);
        Long ownerId = toLong(rr.get("owner_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        if (!"PUTAWAY".equals(String.valueOf(rr.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许处置：" + rr.get("status"));
        }
        String qcResult = String.valueOf(rr.get("qc_result"));
        if ("EXCHANGE".equals(disposalType) && !"GOOD".equals(qcResult)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "只有质检良品可以换货出库");
        }
        if ("SCRAP".equals(disposalType) && "GOOD".equals(qcResult)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "良品不能直接报废，请先质检改判为 DAMAGED/SCRAP");
        }
        BigDecimal putawayQty = toDec(rr.get("putaway_qty"));
        BigDecimal qty = body.get("qty") == null ? putawayQty : requireQty(body.get("qty"), "qty");
        if (qty.compareTo(putawayQty) > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "处置数量不能超过已上架数量 " + plain(putawayQty));
        }
        Long inventoryId = toLong(rr.get("inventory_id"));
        if (inventoryId == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "收货单尚未上架，无法处置");
        }
        String receiptNo = String.valueOf(rr.get("receipt_no"));
        String txnType = "SCRAP".equals(disposalType) ? "SCRAP_OUT" : "EXCHANGE_OUT";
        // QC_FAIL 冻结的库存不能直接减：先按精确数量解冻，再走唯一入口扣减（两条流水均守恒）
        if ("SCRAP".equals(disposalType)) {
            inventoryCoreService.unlock(inventoryId, qty, "QC_FAIL", receiptNo);
        }
        inventoryCoreService.decreaseOnHand(inventoryId, qty, txnType, receiptNo,
                "退货" + ("SCRAP".equals(disposalType) ? "报废" : "换货出库")
                        + (StringUtils.hasText(str(body.get("reason"))) ? "：" + str(body.get("reason")) : ""));

        long id = IdWorker.getId();
        String disposalNo = "RD" + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
        Long locationId = "SCRAP".equals(disposalType)
                ? toLong(rr.get("bad_location_id")) : toLong(rr.get("good_location_id"));
        jdbcTemplate.update("""
                INSERT INTO wms_return_disposal
                    (id, disposal_no, receipt_id, receipt_no, rma_no, owner_id, warehouse_id, sku_id, batch_no,
                     disposal_type, qty, location_id, inventory_id, txn_type, status, reason,
                     create_by, create_time, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DONE', ?, ?, NOW(), NOW(), 0)
                """, id, disposalNo, receiptId, receiptNo, rr.get("rma_no"), ownerId,
                toLong(rr.get("warehouse_id")), toLong(rr.get("sku_id")), rr.get("batch_no"),
                disposalType, qty, locationId, inventoryId, txnType,
                trimToNull(str(body.get("reason"))), operator());

        transition("wms_return_receipt", receiptId, "PUTAWAY",
                "SCRAP".equals(disposalType) ? "SCRAPPED" : "EXCHANGED", "update_time = NOW()");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", String.valueOf(id));
        result.put("disposalNo", disposalNo);
        result.put("receiptNo", receiptNo);
        result.put("disposalType", disposalType);
        result.put("txnType", txnType);
        result.put("qty", plain(qty));
        result.put("status", "DONE");
        finishReplay(requestId, result);
        return result;
    }

    public Map<String, Object> disposalPage(Map<String, Object> body) {
        int pageNum = intOf(body.get("pageNum"), 1);
        int pageSize = Math.min(intOf(body.get("pageSize"), 20), 200);
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "d", body.get("ownerId"));
        if (StringUtils.hasText(str(body.get("disposalNo")))) {
            where.append(" AND d.disposal_no LIKE ? ");
            args.add("%" + str(body.get("disposalNo")).trim() + "%");
        }
        if (StringUtils.hasText(str(body.get("disposalType")))) {
            where.append(" AND d.disposal_type = ? ");
            args.add(str(body.get("disposalType")).trim());
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_return_disposal d " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT d.*, o.owner_name, w.warehouse_name, sk.sku_code, sk.sku_name, l.location_code
                FROM wms_return_disposal d
                LEFT JOIN wms_warehouse.wms_owner o ON o.id = d.owner_id
                LEFT JOIN wms_warehouse.wms_warehouse w ON w.id = d.warehouse_id
                LEFT JOIN wms_warehouse.wms_sku sk ON sk.id = d.sku_id
                LEFT JOIN wms_warehouse.wms_location l ON l.id = d.location_id
                """ + where + " ORDER BY d.id DESC LIMIT ?, ?", pageArgs.toArray());
        return pageOf(camelList(rows), total == null ? 0 : total, pageNum, pageSize);
    }

    // ==================== F-09 逆向追溯与原因码报表 ====================

    public Map<String, Object> trace(Map<String, Object> query) {
        String rmaNo = str(query.get("rmaNo"));
        String sourceOrderNo = str(query.get("sourceOrderNo"));
        String batchNo = str(query.get("batchNo"));
        if (!StringUtils.hasText(rmaNo) && !StringUtils.hasText(sourceOrderNo) && !StringUtils.hasText(batchNo)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "rmaNo/sourceOrderNo/batchNo 至少传一个");
        }
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND owner_id IN (")
                        .append(String.join(",", Collections.nCopies(allowed.size(), "?"))).append(") ");
                args.addAll(allowed);
            }
        }
        if (StringUtils.hasText(rmaNo)) {
            where.append(" AND rma_no = ? ");
            args.add(rmaNo.trim());
        }
        if (StringUtils.hasText(sourceOrderNo)) {
            where.append(" AND source_order_no = ? ");
            args.add(sourceOrderNo.trim());
        }
        if (StringUtils.hasText(batchNo)) {
            where.append(" AND batch_no = ? ");
            args.add(batchNo.trim());
        }
        List<Map<String, Object>> requests = jdbcTemplate.queryForList(
                "SELECT * FROM wms_return_request " + where + " ORDER BY id DESC LIMIT 50", args.toArray());
        List<Map<String, Object>> receipts = List.of();
        List<Map<String, Object>> disposals = List.of();
        List<Map<String, Object>> txns = List.of();
        if (!requests.isEmpty()) {
            List<String> rmaNos = new ArrayList<>();
            List<String> receiptNos = new ArrayList<>();
            for (Map<String, Object> r : requests) {
                rmaNos.add(String.valueOf(r.get("rma_no")));
            }
            String phR = String.join(",", Collections.nCopies(rmaNos.size(), "?"));
            receipts = jdbcTemplate.queryForList(
                    "SELECT * FROM wms_return_receipt WHERE deleted = 0 AND rma_no IN (" + phR + ") ORDER BY id DESC",
                    rmaNos.toArray());
            for (Map<String, Object> rr : receipts) {
                receiptNos.add(String.valueOf(rr.get("receipt_no")));
            }
            if (!receiptNos.isEmpty()) {
                String phRec = String.join(",", Collections.nCopies(receiptNos.size(), "?"));
                disposals = jdbcTemplate.queryForList(
                        "SELECT * FROM wms_return_disposal WHERE deleted = 0 AND receipt_no IN (" + phRec + ") ORDER BY id DESC",
                        receiptNos.toArray());
                txns = jdbcTemplate.queryForList("""
                        SELECT txn_no, txn_type, warehouse_id, owner_id, sku_id, location_id, batch_no,
                               qty_change, qty_before, qty_after, ref_order_no, remark, created_at
                        FROM wms_inventory_txn
                        WHERE deleted = 0 AND txn_type IN ('RETURN_IN','SCRAP_OUT','EXCHANGE_OUT','LOCK','UNLOCK')
                          AND ref_order_no IN (""" + phRec + ") ORDER BY id ASC", receiptNos.toArray());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requests", camelList(requests));
        out.put("receipts", camelList(receipts));
        out.put("disposals", camelList(disposals));
        out.put("txns", camelList(txns));
        return out;
    }

    public Map<String, Object> reasonReport(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerCond(where, args, "r", body.get("ownerId"));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT r.reason_code, COALESCE(rs.reason_name, r.reason_code) AS reason_name,
                       COUNT(*) AS request_count, SUM(r.plan_qty) AS plan_qty
                FROM wms_return_request r
                LEFT JOIN wms_return_reason rs ON rs.reason_code = r.reason_code
                """ + where + " GROUP BY r.reason_code, rs.reason_name ORDER BY plan_qty DESC", args.toArray());
        BigDecimal totalQty = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            BigDecimal q = toDec(row.get("plan_qty"));
            totalQty = totalQty.add(q);
            row.put("plan_qty", plain(q));
            row.put("request_count", String.valueOf(row.get("request_count")));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rows", camelList(rows));
        out.put("totalQty", plain(totalQty));
        out.put("totalRequests", rows.size());
        return out;
    }

    // ==================== 内部工具 ====================

    private Map<String, Object> beginReplay(String requestId, String action) {
        if (!StringUtils.hasText(requestId)) return null;
        return idempotentService.beginOrReplay(requestId.trim(), action, "");
    }

    private void finishReplay(String requestId, Map<String, Object> result) {
        if (StringUtils.hasText(requestId)) {
            idempotentService.finish(requestId.trim(), result);
        }
    }

    private void transition(String table, Long id, String expect, String next, String extraSet, Object... extraArgs) {
        String setSql = StringUtils.hasText(extraSet) ? ", " + extraSet : "";
        int n = jdbcTemplate.update("UPDATE " + table + " SET status = ? " + setSql + ", update_time = NOW() "
                + "WHERE id = ? AND status = ? AND deleted = 0", concatArgs(next, extraArgs, id, expect));
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "状态跃迁被拒：" + expect + " → " + next + "（单据不存在或已被其他操作处理）");
        }
    }

    private static Object[] concatArgs(Object head, Object[] middle, Object... tail) {
        List<Object> all = new ArrayList<>();
        all.add(head);
        if (middle != null) Collections.addAll(all, middle);
        Collections.addAll(all, tail);
        return all.toArray();
    }

    private Map<String, Object> requireRequest(Long id) {
        Map<String, Object> r = one("SELECT * FROM wms_return_request WHERE id = ? AND deleted = 0 LIMIT 1", id);
        if (r == null) throw new BusinessException(BizCode.NOT_FOUND, "退货预约单不存在：" + id);
        return r;
    }

    private Map<String, Object> requireReceipt(Long id) {
        Map<String, Object> r = one("SELECT * FROM wms_return_receipt WHERE id = ? AND deleted = 0 LIMIT 1", id);
        if (r == null) throw new BusinessException(BizCode.NOT_FOUND, "退货收货单不存在：" + id);
        return r;
    }

    /** 写操作确定货主：超管必须显式指定；非超管缺省取唯一授权货主，显式他人 → 40001 */
    private Long resolveWriteOwner(Object raw) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        Long ownerId = raw == null ? null : toLong(raw);
        if (allowed == null) {
            if (ownerId == null) throw new BusinessException(BizCode.FIELD_READONLY, "ownerId 必填");
            return ownerId;
        }
        if (ownerId == null) {
            if (allowed.size() == 1) return allowed.iterator().next();
            throw new BusinessException(BizCode.FIELD_READONLY, "无法确定货主归属，请显式指定 ownerId");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        return ownerId;
    }

    private void requireOwnerExists(Long ownerId) {
        requireMasterExists("wms_warehouse.wms_owner", ownerId, "货主");
    }

    private void requireMasterExists(String table, Long id, String label) {
        Integer c = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE id = ? AND deleted = 0", Integer.class, id);
        if (c == null || c == 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "不存在：" + id);
        }
    }

    private void requireReasonExists(String reasonCode) {
        Integer c = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_return_reason WHERE reason_code = ? AND enabled = 1 AND deleted = 0",
                Integer.class, reasonCode);
        if (c == null || c == 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "退货原因码不存在或已停用：" + reasonCode);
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
        if (!warehouseId.equals(toLong(row.get("warehouse_id")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "不属于对应仓库");
        }
        if (toInt(row.get("status")) != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, label + "已停用：" + locationId);
        }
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

    private Map<String, Object> pageOf(List<Map<String, Object>> records, int total, int pageNum, int pageSize) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    private List<Map<String, Object>> camelList(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>(rows.size());
        for (Map<String, Object> r : rows) out.add(camel(r));
        return out;
    }

    private Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : row.entrySet()) {
            String key = snakeToCamel(e.getKey());
            Object v = e.getValue();
            if (v != null && ("id".equals(key) || key.endsWith("Id"))) {
                v = String.valueOf(v);
            }
            out.put(key, v);
        }
        return out;
    }

    private static String snakeToCamel(String s) {
        StringBuilder b = new StringBuilder();
        boolean nextUpper = false;
        for (char c : s.toCharArray()) {
            if (c == '_') {
                nextUpper = true;
            } else if (nextUpper) {
                b.append(Character.toUpperCase(c));
                nextUpper = false;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }

    private static String plain(BigDecimal v) {
        return v == null ? "0" : v.stripTrailingZeros().toPlainString();
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v).trim();
    }

    private static String trimToNull(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private static String requireText(Object v, String field) {
        String s = trimToNull(str(v));
        if (s == null) throw new BusinessException(BizCode.FIELD_READONLY, field + " 不能为空");
        return s;
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) return null;
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.FIELD_READONLY, "非法 Long：" + s);
        }
    }

    private static Integer toInt(Object v) {
        if (v == null) return null;
        return Integer.parseInt(String.valueOf(v).trim());
    }

    private static BigDecimal toDec(Object v) {
        if (v == null) return BigDecimal.ZERO;
        return new BigDecimal(String.valueOf(v).trim());
    }

    private static int intOf(Object v, int def) {
        if (v == null) return def;
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static java.sql.Timestamp toSqlTimestamp(Object v) {
        if (!StringUtils.hasText(str(v))) return null;
        String s = str(v);
        try {
            return java.sql.Timestamp.valueOf(s.length() == 16 ? s + ":00" : s);
        } catch (IllegalArgumentException e) {
            throw new BusinessException(BizCode.FIELD_READONLY, "expectedAt 格式应为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private static Long requireLong(Object v, String field) {
        Long n = toLong(v);
        if (n == null) throw new BusinessException(BizCode.FIELD_READONLY, field + " 不能为空");
        return n;
    }

    private static BigDecimal requireQty(Object v, String field) {
        BigDecimal q = toDec(v);
        if (q.signum() <= 0) throw new BusinessException(BizCode.FIELD_READONLY, field + " 必须大于 0");
        return q;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
