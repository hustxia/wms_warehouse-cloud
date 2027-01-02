package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsInventoryTxn;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V6.1 一致性对账与差异工单闭环。
 *
 * <p><b>数据源与事务约定</b>：本服务<b>不加 @DS、不加 @Transactional</b>——5 张新表全在主库 wms_warehouse；
 * 库存写入只经 {@link InventoryCoreService#reconcileAdjust}（{@code @DS("inv")} 独立事务，必写
 * {@code wms_inventory.wms_inventory_txn}）；读库存显式限定 {@code wms_inventory.wms_inventory} 与
 * {@code wms_inventory.wms_inventory_txn}。
 *
 * <p><b>核心恒等式</b>：按仓库×货主×SKU×库位四维归集，
 * {@code on_hand = baseline + Σ qty_change}（baseline 为该四维首条流水的 qty_before；
 * 期初为 0 时即 {@code on_hand = Σ qty_change}）与
 * {@code qty_available = on_hand - allocated - locked}。
 * 无流水的期初库存不报假差异，与 V1.1 {@code scripts/reconcile.mjs} 增量口径兼容。
 *
 * <p><b>状态机（集中管理）</b>：DETECTED → ANALYZED → ADJUSTING → REVIEWED → CLOSED；
 * ANALYZED → ADJUSTING 必经双人复核留痕；ADJUSTING → REVIEWED 只能由冲销端点完成；
 * REVIEWED → CLOSED 必经清理复核（恒等式归零 + 流水校验）。
 *
 * <p><b>只追加表</b>：{@code wms_reconcile_review} 无 deleted 列、无改删端点，查询不拼 deleted = 0。
 */
@Service
public class V61ReconcileService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 集中管理的工单状态机：当前状态 → 唯一合法的下一状态 */
    private static final Map<String, String> TRANSITIONS = Map.of(
            "DETECTED", "ANALYZED",
            "ANALYZED", "ADJUSTING",
            "ADJUSTING", "REVIEWED",
            "REVIEWED", "CLOSED");

    /** 状态中文穷举（前端枚举唯一真源在 api/wms_v61.js，此处为服务端契约镜像） */
    private static final Map<String, Map<String, String>> STATUS_CN = Map.ofEntries(
            Map.entry("DETECTED", Map.of("label", "已发现差异", "type", "danger")),
            Map.entry("ANALYZED", Map.of("label", "已分析定因", "type", "warning")),
            Map.entry("ADJUSTING", Map.of("label", "冲销执行中", "type", "primary")),
            Map.entry("REVIEWED", Map.of("label", "冲销已复核", "type", "success")),
            Map.entry("CLOSED", Map.of("label", "差异已闭环", "type", "info")));

    private static final Map<String, String> DIFF_TYPES = Map.of(
            "ON_HAND_EXCESS", "账面在库多于流水合计(盈库)",
            "ON_HAND_SHORTAGE", "账面在库少于流水合计(亏库)",
            "AVAIL_IDENTITY", "可用量恒等式偏离",
            "MIXED", "在库与可用量双重偏离");

    private static final Map<String, String> REASON_CODES = Map.ofEntries(
            Map.entry("ON_HAND_TAMPER", "绕过库存核心直接改账面"),
            Map.entry("COUNT_SURPLUS", "盘点盈库"),
            Map.entry("COUNT_SHORTAGE", "盘点亏库"),
            Map.entry("OCCUPANCY_DRIFT", "占用/冻结量漂移"),
            Map.entry("TXN_LOST", "流水缺失或丢失"),
            Map.entry("SYSTEM_SYNC", "跨系统同步偏移"),
            Map.entry("OTHER", "其他原因"));

    private static final Map<String, String> REVIEW_ACTIONS = Map.of(
            "REASON", "原因与证据登记",
            "SUBMIT", "复核提交",
            "REVIEW", "双人复核确认",
            "ADJUST_CHECK", "冲销流水校验",
            "CLOSE_CHECK", "清理复核");

    private static final Map<String, String> ADJUST_DIRECTIONS = Map.of(
            "INCREASE", "盘盈补增(反向增加)",
            "DECREASE", "盘亏冲减(反向减少)");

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

    // ==================== F-01 元数据 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("diffStatuses", STATUS_CN);
        enums.put("statusTransitions", TRANSITIONS);
        enums.put("diffTypes", DIFF_TYPES);
        enums.put("reasonCodes", REASON_CODES);
        enums.put("reviewActions", REVIEW_ACTIONS);
        enums.put("adjustDirections", ADJUST_DIRECTIONS);
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        out.put("warehouses", warehouses);
        out.put("skus", rows("SELECT id, sku_code, sku_name FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("locations", rows("SELECT id, location_code, warehouse_id FROM wms_location WHERE deleted = 0 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL"
                : allowedWhs.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("currentUser", operator());
        return out;
    }

    // ==================== F-02 在库快照采集与查询 ====================

    public Map<String, Object> snapshotCapture(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_SNAPSHOT_CAPTURE", () -> {
            Long warehouseId = lng(body, "warehouseId");
            Long ownerId = lng(body, "ownerId");
            Long skuId = lng(body, "skuId");
            Long locationId = lng(body, "locationId");
            String batchNo = str(body, "batchNo");
            assertScope(warehouseId, ownerId, true);
            List<Map<String, Object>> inv = queryInventory(warehouseId, ownerId, skuId, locationId, batchNo);
            String snapshotNo = nextNo("V61-SNAP");
            int idx = 0;
            for (Map<String, Object> r : inv) {
                BigDecimal onHand = nz(r.get("qtyOnHand"));
                BigDecimal allocated = nz(r.get("qtyAllocated"));
                BigDecimal locked = nz(r.get("qtyLocked"));
                BigDecimal available = onHand.subtract(allocated).subtract(locked);
                jdbcTemplate.update("""
                        INSERT INTO wms_inventory_snapshot
                          (id, snapshot_no, run_id, warehouse_id, owner_id, sku_id, location_id, batch_no,
                           inventory_id, on_hand, allocated, locked, available, request_id, create_by)
                        VALUES (?, ?, NULL, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, IdWorker.getId(), snapshotNo + "-" + String.format("%05d", ++idx),
                        toLong(r.get("warehouseId")), toLong(r.get("ownerId")), toLong(r.get("skuId")),
                        toLong(r.get("locationId")), r.get("batchNo"), toLong(r.get("id")),
                        onHand, allocated, locked, available, str(body, "requestId"), operator());
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("snapshotNo", snapshotNo);
            r.put("captured", idx);
            r.put("warehouseId", warehouseId == null ? null : String.valueOf(warehouseId));
            r.put("ownerId", ownerId == null ? null : String.valueOf(ownerId));
            r.put("capturedAt", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            return r;
        });
    }

    public Map<String, Object> snapshotPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "s.snapshot_no", str(body, "snapshotNo"), true);
        if (lng(body, "runId") != null) {
            where.append(" AND s.run_id = ? ");
            args.add(lng(body, "runId"));
        }
        appendDimFilters(where, args, "s", body);
        appendOwnerScope(where, "s.owner_id", false);
        appendWarehouseScope(where, "s.warehouse_id", false);
        String base = " FROM wms_inventory_snapshot s ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT s.* " + base + where + " ORDER BY s.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    // ==================== F-03 差异扫描（核心恒等式 + 四维） ====================

    public Map<String, Object> runScan(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_RUN_SCAN", () -> {
            Long warehouseId = lng(body, "warehouseId");
            Long ownerId = lng(body, "ownerId");
            String batchNo = str(body, "batchNo");
            String remark = str(body, "remark");
            assertScope(warehouseId, ownerId, true);

            // 1. 先取上一份快照作为可用量漂移基线（再插入本次快照，避免自己覆盖自己）
            Map<String, Map<String, Object>> prevSnap = latestSnapshotMap(warehouseId, ownerId, batchNo);
            // 2. 四维库存归集与四维流水归集
            Map<String, Map<String, Object>> invGroups = inventoryGroups(warehouseId, ownerId, batchNo);
            Map<String, Map<String, Object>> txnGroups = txnGroups(warehouseId, ownerId, batchNo);

            long runId = IdWorker.getId();
            String runNo = nextNo("V61-RUN");
            jdbcTemplate.update("""
                    INSERT INTO wms_reconcile_run
                      (id, run_no, warehouse_id, owner_id, batch_no, scan_time, status, request_id, remark, create_by)
                    VALUES (?, ?, ?, ?, ?, NOW(), 'RUNNING', ?, ?, ?)
                    """, runId, runNo, warehouseId, ownerId, batchNo, str(body, "requestId"), remark, operator());

            int snapIdx = 0;
            for (Map<String, Object> r : queryInventory(warehouseId, ownerId, null, null, batchNo)) {
                BigDecimal onHand = nz(r.get("qtyOnHand"));
                BigDecimal allocated = nz(r.get("qtyAllocated"));
                BigDecimal locked = nz(r.get("qtyLocked"));
                jdbcTemplate.update("""
                        INSERT INTO wms_inventory_snapshot
                          (id, snapshot_no, run_id, warehouse_id, owner_id, sku_id, location_id, batch_no,
                           inventory_id, on_hand, allocated, locked, available, request_id, create_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, IdWorker.getId(), runNo + "-S" + String.format("%05d", ++snapIdx), runId,
                        toLong(r.get("warehouseId")), toLong(r.get("ownerId")), toLong(r.get("skuId")),
                        toLong(r.get("locationId")), r.get("batchNo"), toLong(r.get("id")),
                        onHand, allocated, locked, onHand.subtract(allocated).subtract(locked),
                        str(body, "requestId"), operator());
            }

            List<Map<String, Object>> diffs = new ArrayList<>();
            int seq = 0;
            for (Map.Entry<String, Map<String, Object>> e : invGroups.entrySet()) {
                String key = e.getKey();
                Map<String, Object> inv = e.getValue();
                Map<String, Object> txn = txnGroups.get(key);
                BigDecimal txnRows = txn == null ? BigDecimal.ZERO : nz(txn.get("txnRows"));
                // 流水视角账面量 = 按 id 排序最后一笔 qty_after（与 qty_after-qty_before=qty_change 链自洽），
                // 不能用 baseline + SUM(qty_change)：冲销流水加入后会重复计入期初基线。
                BigDecimal txnSum = txn == null ? BigDecimal.ZERO : nz(txn.get("txnAfter"));
                BigDecimal onHand = nz(inv.get("onHand"));
                BigDecimal allocated = nz(inv.get("allocated"));
                BigDecimal locked = nz(inv.get("locked"));
                BigDecimal available = nz(inv.get("available"));
                BigDecimal identityGap = available.subtract(onHand.subtract(allocated).subtract(locked));
                Map<String, Object> snap = prevSnap.get(key);
                BigDecimal snapGap = snap == null ? BigDecimal.ZERO : available.subtract(nz(snap.get("available")));
                // 无流水的期初库存不做绝对值对账，避免干净库报假差异
                BigDecimal onHandGap = txnRows.signum() > 0 ? onHand.subtract(txnSum) : BigDecimal.ZERO;
                // qty_available 是生成列，identityGap 恒为 0；可用量偏离靠与上次快照对比发现。
                // 在库量本身已偏离时，偏差由 ON_HAND_EXCESS/SHORTAGE 表达，不重复计入 availDiff。
                BigDecimal availDiff = identityGap.signum() != 0 ? identityGap
                        : (onHandGap.signum() == 0 ? snapGap : BigDecimal.ZERO);

                if (onHandGap.signum() == 0 && availDiff.signum() == 0) continue;

                String diffType;
                if (onHandGap.signum() != 0 && availDiff.signum() != 0) diffType = "MIXED";
                else if (onHandGap.signum() != 0) diffType = onHandGap.signum() > 0 ? "ON_HAND_EXCESS" : "ON_HAND_SHORTAGE";
                else diffType = "AVAIL_IDENTITY";

                long diffId = IdWorker.getId();
                String diffNo = runNo + "-D" + String.format("%03d", ++seq);
                jdbcTemplate.update("""
                        INSERT INTO wms_reconcile_diff
                          (id, diff_no, run_id, run_no, warehouse_id, owner_id, sku_id, location_id,
                           batch_no, inventory_id, on_hand, txn_sum, allocated, locked, available, avail_diff,
                           diff_type, status, request_id, create_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DETECTED', ?, ?)
                        """, diffId, diffNo, runId, runNo,
                        toLong(inv.get("warehouseId")), toLong(inv.get("ownerId")),
                        toLong(inv.get("skuId")), toLong(inv.get("locationId")),
                        inv.get("batchNo"), toLong(inv.get("inventoryId")),
                        onHand, txnSum, allocated, locked, available, availDiff, diffType,
                        str(body, "requestId"), operator());
                Map<String, Object> d = new LinkedHashMap<>();
                d.put("diffId", String.valueOf(diffId));
                d.put("diffNo", diffNo);
                d.put("warehouseId", String.valueOf(inv.get("warehouseId")));
                d.put("ownerId", String.valueOf(inv.get("ownerId")));
                d.put("skuId", String.valueOf(inv.get("skuId")));
                d.put("locationId", String.valueOf(inv.get("locationId")));
                d.put("onHand", plain(onHand));
                d.put("txnSum", plain(txnSum));
                d.put("availDiff", plain(availDiff));
                d.put("diffType", diffType);
                d.put("status", "DETECTED");
                diffs.add(d);
            }
            int n = update("""
                    UPDATE wms_reconcile_run
                    SET status = 'FINISHED', total_checked = ?, diff_count = ?, snapshot_count = ?,
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'RUNNING'
                    """, invGroups.size(), diffs.size(), snapIdx, operator(), runId);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "对账任务状态更新失败");

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("runId", String.valueOf(runId));
            r.put("runNo", runNo);
            r.put("status", "FINISHED");
            r.put("totalChecked", invGroups.size());
            r.put("diffCount", diffs.size());
            r.put("snapshotCount", snapIdx);
            r.put("scanTime", LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")));
            r.put("diffs", diffs);
            return r;
        });
    }

    public Map<String, Object> runPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "r.run_no", str(body, "runNo"), true);
        appendText(where, args, "r.status", str(body, "status"), false);
        appendText(where, args, "r.batch_no", str(body, "batchNo"), true);
        if (lng(body, "warehouseId") != null) {
            assertScope(lng(body, "warehouseId"), null, false);
            where.append(" AND r.warehouse_id = ? ");
            args.add(lng(body, "warehouseId"));
        }
        if (lng(body, "ownerId") != null) {
            assertScope(null, lng(body, "ownerId"), false);
            where.append(" AND r.owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendOwnerScopeNullable(where, "r.owner_id");
        appendWarehouseScopeNullable(where, "r.warehouse_id");
        String base = " FROM wms_reconcile_run r ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT r.* " + base + where + " ORDER BY r.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    public Map<String, Object> runDetail(Map<String, Object> body) {
        Long runId = lng(body, "id");
        if (runId == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        Map<String, Object> run = one("SELECT * FROM wms_reconcile_run WHERE id = ? AND deleted = 0", runId);
        if (run == null) throw new BusinessException(BizCode.NOT_FOUND, "对账任务不存在");
        assertScope(toLong(run.get("warehouseId")), toLong(run.get("ownerId")), false);
        Map<String, Object> out = new LinkedHashMap<>(run);
        out.put("diffs", rows("SELECT * FROM wms_reconcile_diff WHERE run_id = ? AND deleted = 0 ORDER BY id", runId));
        out.put("snapshots", rows("SELECT * FROM wms_inventory_snapshot WHERE run_id = ? AND deleted = 0 ORDER BY id", runId));
        return out;
    }

    // ==================== F-04 工单分页、详情、集中状态机 ====================

    public Map<String, Object> diffPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "d.diff_no", str(body, "diffNo"), true);
        appendText(where, args, "d.run_no", str(body, "runNo"), true);
        appendText(where, args, "d.status", str(body, "status"), false);
        appendText(where, args, "d.diff_type", str(body, "diffType"), false);
        appendText(where, args, "d.reason_code", str(body, "reasonCode"), false);
        appendText(where, args, "d.adjust_no", str(body, "adjustNo"), true);
        if (lng(body, "runId") != null) {
            where.append(" AND d.run_id = ? ");
            args.add(lng(body, "runId"));
        }
        appendDimFilters(where, args, "d", body);
        appendOwnerScope(where, "d.owner_id", false);
        appendWarehouseScope(where, "d.warehouse_id", false);
        String base = " FROM wms_reconcile_diff d ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT d.* " + base + where + " ORDER BY d.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    public Map<String, Object> diffDetail(Map<String, Object> body) {
        Long diffId = lng(body, "id");
        if (diffId == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        Map<String, Object> diff = requireDiff(diffId, false);
        Map<String, Object> out = new LinkedHashMap<>(diff);
        // 只追加表查询：不拼 deleted = 0
        out.put("reviews", rows("SELECT * FROM wms_reconcile_review WHERE diff_id = ? ORDER BY id", diffId));
        out.put("adjusts", rows("SELECT * FROM wms_reconcile_adjust WHERE diff_id = ? AND deleted = 0 ORDER BY id", diffId));
        return out;
    }

    public Map<String, Object> diffTransition(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_DIFF_TRANSITION", () -> {
            Long diffId = lng(body, "diffId");
            String target = str(body, "targetStatus");
            if (diffId == null || !StringUtils.hasText(target)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "diffId/targetStatus 必填");
            }
            Map<String, Object> diff = requireDiff(diffId, true);
            String current = str(diff, "status");
            assertTransition(current, target);
            if ("ADJUSTING".equals(target)) {
                requireReason(diff);
                requireDualReview(diffId);
            }
            if ("CLOSED".equals(target)) {
                return closeInternal(diff, str(body, "requestId"), str(body, "comment"));
            }
            int n = update("""
                    UPDATE wms_reconcile_diff
                    SET status = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = ? AND deleted = 0
                    """, target, operator(), diffId, current);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "工单状态跃迁失败（并发冲突）");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("diffId", String.valueOf(diffId));
            r.put("diffNo", diff.get("diffNo"));
            r.put("fromStatus", current);
            r.put("status", target);
            return r;
        });
    }

    // ==================== F-05 差异原因分类与证据登记（只追加） ====================

    public Map<String, Object> diffReason(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_DIFF_REASON", () -> {
            Long diffId = lng(body, "diffId");
            String reasonCode = str(body, "reasonCode");
            String reason = str(body, "reason");
            Object evidence = body.get("evidence");
            if (evidence == null) evidence = str(body, "evidenceJson");
            if (diffId == null || !REASON_CODES.containsKey(reasonCode) || !StringUtils.hasText(reason)
                    || evidence == null || String.valueOf(evidence).isBlank()) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "diffId、reasonCode(" + REASON_CODES.keySet() + ")、reason、evidence 均必填");
            }
            Map<String, Object> diff = requireDiff(diffId, true);
            String status = str(diff, "status");
            if (!"DETECTED".equals(status) && !"ANALYZED".equals(status)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅 DETECTED/ANALYZED 状态允许登记原因与证据");
            }
            String evidenceJson = truncate(json(evidence));
            long reviewId = appendReview(diffId, str(diff, "diffNo"), "REASON", operator(), operator(), 0,
                    reasonCode, reason, evidenceJson, str(body, "requestId"));
            int n = update("""
                    UPDATE wms_reconcile_diff
                    SET reason_code = ?, reason = ?, evidence_json = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND status IN ('DETECTED','ANALYZED') AND deleted = 0
                    """, reasonCode, reason, evidenceJson, operator(), diffId);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "差异原因登记失败（并发冲突）");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("diffId", String.valueOf(diffId));
            r.put("diffNo", diff.get("diffNo"));
            r.put("reviewId", String.valueOf(reviewId));
            r.put("reasonCode", reasonCode);
            r.put("reason", reason);
            r.put("evidenceLogged", true);
            return r;
        });
    }

    // ==================== F-08 双人制复核（提交 + 确认，只追加） ====================

    public Map<String, Object> reviewSubmit(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_REVIEW_SUBMIT", () -> {
            Long diffId = lng(body, "diffId");
            String reviewer = str(body, "reviewer");
            String comment = str(body, "comment");
            if (diffId == null || !StringUtils.hasText(reviewer)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "diffId/reviewer 必填");
            }
            Map<String, Object> diff = requireDiff(diffId, true);
            if (!"ANALYZED".equals(str(diff, "status"))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅 ANALYZED 状态允许提交双人复核");
            }
            requireReason(diff);
            String submitter = operator();
            if (submitter.equals(reviewer)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "提交人与复核人不得相同（双人制）");
            }
            long reviewId = appendReview(diffId, str(diff, "diffNo"), "SUBMIT", submitter, reviewer, 0,
                    str(diff, "reasonCode"), comment, json(body.get("evidence")), str(body, "requestId"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("reviewId", String.valueOf(reviewId));
            r.put("diffId", String.valueOf(diffId));
            r.put("diffNo", diff.get("diffNo"));
            r.put("submitBy", submitter);
            r.put("reviewerBy", reviewer);
            r.put("reviewerAssigned", true);
            return r;
        });
    }

    public Map<String, Object> reviewConfirm(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_REVIEW_CONFIRM", () -> {
            Long diffId = lng(body, "diffId");
            String comment = str(body, "comment");
            if (diffId == null) throw new BusinessException(BizCode.BIZ_FAIL, "diffId 必填");
            Map<String, Object> diff = requireDiff(diffId, true);
            if (!"ANALYZED".equals(str(diff, "status"))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅 ANALYZED 状态允许复核确认");
            }
            String reviewer = operator();
            // 只追加表查询：不拼 deleted = 0
            List<Map<String, Object>> submits = rows("""
                    SELECT * FROM wms_reconcile_review
                    WHERE diff_id = ? AND action = 'SUBMIT' AND reviewer_by = ? AND submit_by <> ?
                    ORDER BY id DESC
                    """, diffId, reviewer, reviewer);
            if (submits.isEmpty()) {
                throw new BusinessException(BizCode.FIELD_READONLY,
                        "未找到匹配的复核提交，或提交人与复核人相同（双人制）");
            }
            String submitter = str(submits.get(0), "submitBy");
            long reviewId = appendReview(diffId, str(diff, "diffNo"), "REVIEW", submitter, reviewer, 1,
                    str(diff, "reasonCode"), comment, json(body.get("evidence")), str(body, "requestId"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("reviewId", String.valueOf(reviewId));
            r.put("diffId", String.valueOf(diffId));
            r.put("diffNo", diff.get("diffNo"));
            r.put("submitBy", submitter);
            r.put("reviewerBy", reviewer);
            r.put("dualCheck", 1);
            r.put("preAdjustReviewPassed", true);
            return r;
        });
    }

    // ==================== F-06 / F-07 冲销调整（唯一入口 InventoryCoreService） ====================

    public Map<String, Object> adjustExecute(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_ADJUST_EXECUTE", () -> {
            Long diffId = lng(body, "diffId");
            if (diffId == null) throw new BusinessException(BizCode.BIZ_FAIL, "diffId 必填");
            Map<String, Object> diff = requireDiff(diffId, true);
            assertTransition(str(diff, "status"), "REVIEWED", true);
            if (!"ADJUSTING".equals(str(diff, "status"))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅 ADJUSTING 状态可执行冲销");
            }
            if (count("SELECT COUNT(*) FROM wms_reconcile_adjust WHERE diff_id = ? AND result = 'SUCCESS' AND deleted = 0", diffId) > 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "该差异工单已完成冲销，禁止重复冲销");
            }
            requireDualReview(diffId);

            BigDecimal onHand = nz(diff.get("onHand"));
            BigDecimal txnSum = nz(diff.get("txnSum"));
            BigDecimal gap = onHand.subtract(txnSum);
            if ("AVAIL_IDENTITY".equals(str(diff, "diffType"))) {
                // 占用/冻结漂移：绝不修改在库量，只核验占用修复后恒等式已恢复
                BigDecimal[] gaps = currentGaps(
                        toLong(diff.get("warehouseId")), toLong(diff.get("ownerId")),
                        toLong(diff.get("skuId")), toLong(diff.get("locationId")), toLong(diff.get("runId")));
                if (gaps[0].signum() != 0 || gaps[1].signum() != 0) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "可用量恒等式差异尚未修复，禁止以在库冲销方式修复（需先修复占用/冻结）");
                }
                Map<String, Object> review = latestDualReview(diffId);
                String note = "占用/冻结恒等式已恢复，无需在库冲销（零库存写入）";
                appendReview(diffId, str(diff, "diffNo"), "ADJUST_CHECK",
                        str(review, "submitBy"), str(review, "reviewerBy"), 1,
                        str(diff, "reasonCode"), note, null, str(body, "requestId"));
                int n0 = update("""
                        UPDATE wms_reconcile_diff
                        SET status = 'REVIEWED', update_by = ?, update_time = NOW()
                        WHERE id = ? AND status = 'ADJUSTING' AND deleted = 0
                        """, operator(), diffId);
                if (n0 != 1) throw new BusinessException(BizCode.FIELD_READONLY, "工单状态回写失败（条件 UPDATE 影响行数≠1）");
                Map<String, Object> r0 = new LinkedHashMap<>();
                r0.put("diffId", String.valueOf(diffId));
                r0.put("diffNo", diff.get("diffNo"));
                r0.put("direction", "NONE");
                r0.put("qty", "0");
                r0.put("txnId", null);
                r0.put("txnNo", null);
                r0.put("status", "REVIEWED");
                r0.put("reversed", false);
                r0.put("note", note);
                return r0;
            }
            if (gap.signum() == 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "差额为 0，无需冲销");
            }
            String direction = str(body, "direction");
            BigDecimal qty = dec(body, "qty");
            if (direction == null) direction = gap.signum() > 0 ? "DECREASE" : "INCREASE";
            if (!ADJUST_DIRECTIONS.containsKey(direction)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "direction 必须为 " + ADJUST_DIRECTIONS.keySet());
            }
            if (qty == null) qty = gap.abs();
            if (qty.signum() <= 0) throw new BusinessException(BizCode.BIZ_FAIL, "冲销数量 qty 必须大于 0");
            BigDecimal expectQty = gap.abs();
            if (qty.compareTo(expectQty) != 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "冲销数量与差异量不一致（期望 " + plain(expectQty) + "）");
            }
            if (("INCREASE".equals(direction) && gap.signum() >= 0)
                    || ("DECREASE".equals(direction) && gap.signum() <= 0)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "冲销方向与差异方向相反");
            }

            Long inventoryId = toLong(diff.get("inventoryId"));
            if (inventoryId == null || inventoryId <= 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "差异工单无有效代表库存行，无法冲销");
            }
            Map<String, Object> inv = one("""
                    SELECT id, warehouse_id, owner_id, sku_id, location_id, qty_on_hand
                    FROM wms_inventory.wms_inventory
                    WHERE id = ? AND deleted = 0
                    """, inventoryId);
            if (inv == null) throw new BusinessException(BizCode.NOT_FOUND, "库存记录不存在：" + inventoryId);
            if (!String.valueOf(inv.get("warehouseId")).equals(String.valueOf(diff.get("warehouseId")))
                    || !String.valueOf(inv.get("ownerId")).equals(String.valueOf(diff.get("ownerId")))
                    || !String.valueOf(inv.get("skuId")).equals(String.valueOf(diff.get("skuId")))
                    || !String.valueOf(inv.get("locationId")).equals(String.valueOf(diff.get("locationId")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "库存行四维与差异工单不一致，禁止冲销");
            }
            ownerScopeGuard.assertOwnerAllowed(toLong(inv.get("ownerId")));
            warehouseScopeGuard.assertWriteWarehouse(toLong(inv.get("warehouseId")));
            BigDecimal before = nz(inv.get("qtyOnHand"));
            BigDecimal target = "INCREASE".equals(direction) ? before.add(qty) : before.subtract(qty);
            if (target.signum() < 0) throw new BusinessException(BizCode.FIELD_READONLY, "冲销后在库量不能为负");

            String adjustNo = nextNo("V61-ADJ");
            String remark = "V6.1 差异工单 " + diff.get("diffNo") + " 反向冲销"
                    + (StringUtils.hasText(str(body, "remark")) ? "：" + str(body, "remark") : "");
            // 唯一库存写入口：条件 UPDATE + 必写 ADJUST 流水，qty_after - qty_before = qty_change
            WmsInventoryTxn txn = inventoryCoreService.reconcileAdjust(inventoryId, target, adjustNo, remark);
            BigDecimal change = txn.getQtyChange() == null ? BigDecimal.ZERO : txn.getQtyChange();
            BigDecimal txnBefore = txn.getQtyBefore() == null ? BigDecimal.ZERO : txn.getQtyBefore();
            BigDecimal txnAfter = txn.getQtyAfter() == null ? BigDecimal.ZERO : txn.getQtyAfter();
            if (txnAfter.subtract(txnBefore).compareTo(change) != 0 || change.abs().compareTo(qty) != 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "库存核心流水恒等式异常，冲销未完成");
            }
            long adjustId = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_reconcile_adjust
                      (id, adjust_no, diff_id, diff_no, inventory_id, direction, qty, before_qty, target_qty,
                       txn_id, txn_no, result, request_id, remark, create_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'SUCCESS', ?, ?, ?)
                    """, adjustId, adjustNo, diffId, diff.get("diffNo"), inventoryId, direction, qty,
                    txnBefore, txnAfter, toLong(txn.getId()), txn.getTxnNo(),
                    str(body, "requestId"), remark, operator());

            Map<String, Object> review = latestDualReview(diffId);
            appendReview(diffId, str(diff, "diffNo"), "ADJUST_CHECK",
                    str(review, "submitBy"), str(review, "reviewerBy"), 1,
                    str(diff, "reasonCode"), "冲销流水 " + txn.getTxnNo() + " 校验通过", null, str(body, "requestId"));
            int n = update("""
                    UPDATE wms_reconcile_diff
                    SET status = 'REVIEWED', adjust_no = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'ADJUSTING' AND deleted = 0
                    """, adjustNo, operator(), diffId);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "冲销后工单状态回写失败（条件 UPDATE 影响行数≠1）");

            Map<String, Object> r = new LinkedHashMap<>();
            r.put("adjustId", String.valueOf(adjustId));
            r.put("adjustNo", adjustNo);
            r.put("diffId", String.valueOf(diffId));
            r.put("diffNo", diff.get("diffNo"));
            r.put("inventoryId", String.valueOf(inventoryId));
            r.put("direction", direction);
            r.put("qty", plain(qty));
            r.put("txnId", String.valueOf(txn.getId()));
            r.put("txnNo", txn.getTxnNo());
            r.put("before", plain(txnBefore));
            r.put("after", plain(txnAfter));
            r.put("qtyChange", plain(change));
            r.put("status", "REVIEWED");
            return r;
        });
    }

    public Map<String, Object> adjustPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE a.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "a.adjust_no", str(body, "adjustNo"), true);
        appendText(where, args, "a.result", str(body, "result"), false);
        if (lng(body, "diffId") != null) {
            where.append(" AND a.diff_id = ? ");
            args.add(lng(body, "diffId"));
        }
        if (lng(body, "inventoryId") != null) {
            where.append(" AND a.inventory_id = ? ");
            args.add(lng(body, "inventoryId"));
        }
        appendText(where, args, "a.request_id", str(body, "requestId"), false);
        // 通过差异工单收窄货主/仓库范围
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        if (allowedOwners != null) {
            if (allowedOwners.isEmpty()) where.append(" AND 1 = 0 ");
            else where.append(" AND a.diff_id IN (SELECT d.id FROM wms_reconcile_diff d WHERE d.owner_id IN (")
                    .append(allowedOwners.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
        }
        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        if (allowedWhs != null) {
            if (allowedWhs.isEmpty()) where.append(" AND 1 = 0 ");
            else where.append(" AND a.diff_id IN (SELECT d.id FROM wms_reconcile_diff d WHERE d.warehouse_id IN (")
                    .append(allowedWhs.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
        }
        String base = " FROM wms_reconcile_adjust a ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT a.* " + base + where + " ORDER BY a.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    public Map<String, Object> adjustDetail(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        Map<String, Object> adjust = one("SELECT * FROM wms_reconcile_adjust WHERE id = ? AND deleted = 0", id);
        if (adjust == null) throw new BusinessException(BizCode.NOT_FOUND, "冲销调整单不存在");
        Map<String, Object> diff = requireDiff(toLong(adjust.get("diffId")), false);
        assertScope(toLong(diff.get("warehouseId")), toLong(diff.get("ownerId")), false);
        Map<String, Object> out = new LinkedHashMap<>(adjust);
        Long txnId = toLong(adjust.get("txnId"));
        out.put("txn", txnId == null || txnId <= 0 ? null
                : one("SELECT * FROM wms_inventory.wms_inventory_txn WHERE id = ?", txnId));
        return out;
    }

    // ==================== F-11 只追加审计日志分页 ====================

    public Map<String, Object> reviewPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "r.review_no", str(body, "reviewNo"), true);
        appendText(where, args, "r.action", str(body, "action"), false);
        appendText(where, args, "r.submit_by", str(body, "submitBy"), false);
        appendText(where, args, "r.reviewer_by", str(body, "reviewerBy"), false);
        appendText(where, args, "r.request_id", str(body, "requestId"), false);
        if (lng(body, "diffId") != null) {
            where.append(" AND r.diff_id = ? ");
            args.add(lng(body, "diffId"));
        }
        appendOwnerScope(where, "d.owner_id", false);
        appendWarehouseScope(where, "d.warehouse_id", false);
        // 只追加表 wms_reconcile_review：查询 SQL 不拼 deleted = 0
        String base = " FROM wms_reconcile_review r LEFT JOIN wms_reconcile_diff d ON d.id = r.diff_id ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT r.* " + base + where + " ORDER BY r.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    // ==================== F-12 清理复核与闭环 ====================

    public Map<String, Object> diffClose(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V61_DIFF_CLOSE", () -> {
            Long diffId = lng(body, "diffId");
            if (diffId == null) throw new BusinessException(BizCode.BIZ_FAIL, "diffId 必填");
            Map<String, Object> diff = requireDiff(diffId, true);
            assertTransition(str(diff, "status"), "CLOSED");
            return closeInternal(diff, str(body, "requestId"), str(body, "comment"));
        });
    }

    private Map<String, Object> closeInternal(Map<String, Object> diff, String requestId, String comment) {
        String current = str(diff, "status");
        assertTransition(current, "CLOSED");
        Long diffId = toLong(diff.get("id"));
        Long warehouseId = toLong(diff.get("warehouseId"));
        Long ownerId = toLong(diff.get("ownerId"));
        Long skuId = toLong(diff.get("skuId"));
        Long locationId = toLong(diff.get("locationId"));

        // 清理复核 1：四维在库恒等式与可用量恒等式必须归零
        BigDecimal[] gaps = currentGaps(warehouseId, ownerId, skuId, locationId, toLong(diff.get("runId")));
        BigDecimal onHandGap = gaps[0];
        BigDecimal identityGap = gaps[1];
        if (identityGap.signum() != 0 || onHandGap.signum() != 0) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "清理复核未通过：在库差额 " + plain(onHandGap) + "，可用量恒等式差额 " + plain(identityGap));
        }
        // 清理复核 2：非 AVAIL_IDENTITY 差异的 SUCCESS 冲销单必须关联一条合法 ADJUST 流水
        List<Map<String, Object>> adjusts = rows("""
                SELECT * FROM wms_reconcile_adjust
                WHERE diff_id = ? AND result = 'SUCCESS' AND txn_id > 0 AND deleted = 0
                """, diffId);
        if (adjusts.isEmpty() && !"AVAIL_IDENTITY".equals(str(diff, "diffType"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "清理复核未通过：无已执行的冲销调整单");
        }
        for (Map<String, Object> a : adjusts) {
            Long txnId = toLong(a.get("txnId"));
            Map<String, Object> t = one("""
                    SELECT txn_type, qty_before, qty_after, qty_change
                    FROM wms_inventory.wms_inventory_txn WHERE id = ?
                    """, txnId);
            if (t == null || !"ADJUST".equals(t.get("txnType"))
                    || nz(t.get("qtyAfter")).subtract(nz(t.get("qtyBefore"))).compareTo(nz(t.get("qtyChange"))) != 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "清理复核未通过：冲销流水校验失败");
            }
        }
        int n = update("""
                UPDATE wms_reconcile_diff
                SET status = 'CLOSED', update_by = ?, update_time = NOW()
                WHERE id = ? AND status = 'REVIEWED' AND deleted = 0
                """, operator(), diffId);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "工单闭环失败（条件 UPDATE 影响行数≠1）");
        Map<String, Object> review = latestDualReview(diffId);
        appendReview(diffId, str(diff, "diffNo"), "CLOSE_CHECK",
                str(review, "submitBy"), str(review, "reviewerBy"), 1,
                str(diff, "reasonCode"), comment == null ? "清理复核通过：恒等式归零、冲销流水合法" : comment,
                null, requestId);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("diffId", String.valueOf(diffId));
        r.put("diffNo", diff.get("diffNo"));
        r.put("fromStatus", current);
        r.put("status", "CLOSED");
        r.put("clean", true);
        r.put("onHandGap", plain(onHandGap));
        r.put("identityGap", plain(identityGap));
        return r;
    }

    // ==================== F-09 差异趋势与仓库/货主汇总 ====================

    public Map<String, Object> statsTrend(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (lng(body, "days") != null && lng(body, "days") > 0) {
            where.append(" AND create_time >= DATE_SUB(NOW(), INTERVAL ? DAY) ");
            args.add(lng(body, "days").intValue());
        }
        if (lng(body, "warehouseId") != null) {
            assertScope(lng(body, "warehouseId"), null, false);
            where.append(" AND warehouse_id = ? ");
            args.add(lng(body, "warehouseId"));
        }
        if (lng(body, "ownerId") != null) {
            assertScope(null, lng(body, "ownerId"), false);
            where.append(" AND owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendOwnerScope(where, "owner_id", false);
        appendWarehouseScope(where, "warehouse_id", false);
        List<Map<String, Object>> byDay = rows("""
                SELECT DATE(create_time) AS stat_date, COUNT(*) AS diff_count,
                       SUM(CASE WHEN status = 'CLOSED' THEN 1 ELSE 0 END) AS closed_count,
                       SUM(ABS(avail_diff)) AS total_avail_diff
                FROM wms_reconcile_diff """ + where + """
                GROUP BY DATE(create_time) ORDER BY stat_date
                """, args.toArray());
        List<Map<String, Object>> byType = rows("""
                SELECT diff_type, status, COUNT(*) AS diff_count
                FROM wms_reconcile_diff """ + where + """
                GROUP BY diff_type, status ORDER BY diff_type, status
                """, args.toArray());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("byDay", byDay);
        r.put("byType", byType);
        r.put("total", byDay.stream().mapToInt(m -> intOf(m.get("diffCount"), 0)).sum());
        return r;
    }

    public Map<String, Object> statsSummary(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (lng(body, "warehouseId") != null) {
            assertScope(lng(body, "warehouseId"), null, false);
            where.append(" AND warehouse_id = ? ");
            args.add(lng(body, "warehouseId"));
        }
        if (lng(body, "ownerId") != null) {
            assertScope(null, lng(body, "ownerId"), false);
            where.append(" AND owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendOwnerScope(where, "owner_id", false);
        appendWarehouseScope(where, "warehouse_id", false);
        List<Map<String, Object>> byWarehouse = rows("""
                SELECT warehouse_id, COUNT(*) AS diff_count,
                       SUM(CASE WHEN status = 'CLOSED' THEN 1 ELSE 0 END) AS closed_count,
                       SUM(CASE WHEN status <> 'CLOSED' THEN 1 ELSE 0 END) AS open_count
                FROM wms_reconcile_diff """ + where + """
                GROUP BY warehouse_id ORDER BY warehouse_id
                """, args.toArray());
        List<Map<String, Object>> byOwner = rows("""
                SELECT owner_id, COUNT(*) AS diff_count,
                       SUM(CASE WHEN status = 'CLOSED' THEN 1 ELSE 0 END) AS closed_count,
                       SUM(CASE WHEN status <> 'CLOSED' THEN 1 ELSE 0 END) AS open_count
                FROM wms_reconcile_diff """ + where + """
                GROUP BY owner_id ORDER BY owner_id
                """, args.toArray());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("byWarehouse", byWarehouse);
        r.put("byOwner", byOwner);
        r.put("totalDiff", byWarehouse.stream().mapToInt(m -> intOf(m.get("diffCount"), 0)).sum());
        return r;
    }

    // ==================== F-10 只读 CSV 导出 ====================

    public Map<String, Object> exportDiffCsv(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "d.run_no", str(body, "runNo"), true);
        appendText(where, args, "d.status", str(body, "status"), false);
        appendText(where, args, "d.diff_type", str(body, "diffType"), false);
        if (lng(body, "warehouseId") != null) {
            assertScope(lng(body, "warehouseId"), null, false);
            where.append(" AND d.warehouse_id = ? ");
            args.add(lng(body, "warehouseId"));
        }
        if (lng(body, "ownerId") != null) {
            assertScope(null, lng(body, "ownerId"), false);
            where.append(" AND d.owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendOwnerScope(where, "d.owner_id", false);
        appendWarehouseScope(where, "d.warehouse_id", false);
        List<Map<String, Object>> recs = rows("""
                SELECT d.diff_no, d.run_no, d.warehouse_id, d.owner_id, d.sku_id, d.location_id,
                       d.on_hand, d.txn_sum, d.available, d.avail_diff, d.diff_type,
                       d.reason_code, d.status, d.adjust_no, d.create_time
                FROM wms_reconcile_diff d """ + where + """
                ORDER BY d.id DESC LIMIT 5000
                """, args.toArray());
        List<String> headers = List.of("差异工单号", "对账任务号", "仓库ID", "货主ID", "SKU ID", "库位ID",
                "在库量", "流水合计", "可用量", "可用量偏差", "差异类型", "原因编码", "状态", "冲销单号", "发现时间");
        String[] cols = {"diffNo", "runNo", "warehouseId", "ownerId", "skuId", "locationId",
                "onHand", "txnSum", "available", "availDiff", "diffType",
                "reasonCode", "status", "adjustNo", "createTime"};
        StringBuilder csv = new StringBuilder("\ufeff").append(String.join(",", headers)).append("\r\n");
        for (Map<String, Object> r : recs) {
            List<String> cells = new ArrayList<>();
            for (String c : cols) cells.add(csvCell(r.get(c)));
            csv.append(String.join(",", cells)).append("\r\n");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fileName", "v61-reconcile-diff-" + LocalDate.now() + ".csv");
        out.put("contentType", "text/csv;charset=UTF-8");
        out.put("readOnly", true);
        out.put("headers", headers);
        out.put("rowCount", recs.size());
        out.put("csv", csv.toString());
        return out;
    }

    // ==================== 内部：状态机、复核、范围与数据查询 ====================

    private void assertTransition(String current, String target) {
        assertTransition(current, target, false);
    }

    private void assertTransition(String current, String target, boolean fromAdjustExecute) {
        if (!StringUtils.hasText(current) || !StringUtils.hasText(target)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "当前状态与目标状态均必填");
        }
        if ("ADJUSTING".equals(current) && "REVIEWED".equals(target) && !fromAdjustExecute) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "非法跃迁：ADJUSTING → REVIEWED 只能由冲销端点 /adjust/execute 完成");
        }
        String allowed = TRANSITIONS.get(current);
        if (!target.equals(allowed)) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "非法状态跃迁：" + current + " → " + target + "（仅允许 " + current + " → " + allowed + "）");
        }
    }

    private Map<String, Object> requireDiff(Long diffId, boolean write) {
        Map<String, Object> diff = one("SELECT * FROM wms_reconcile_diff WHERE id = ? AND deleted = 0", diffId);
        if (diff == null) throw new BusinessException(BizCode.NOT_FOUND, "差异工单不存在：" + diffId);
        assertScope(toLong(diff.get("warehouseId")), toLong(diff.get("ownerId")), write);
        return diff;
    }

    private void requireReason(Map<String, Object> diff) {
        if (!StringUtils.hasText(str(diff, "reasonCode")) || !StringUtils.hasText(str(diff, "reason"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "冲销前必须先登记差异原因与证据");
        }
    }

    private void requireDualReview(Long diffId) {
        // 只追加表查询：不拼 deleted = 0
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM wms_reconcile_review
                WHERE diff_id = ? AND action = 'REVIEW' AND dual_check = 1
                  AND submit_by IS NOT NULL AND reviewer_by IS NOT NULL AND submit_by <> reviewer_by
                """, Integer.class, diffId);
        if (n == null || n == 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "冲销前必经双人复核（提交人与复核人不得相同）");
        }
    }

    private Map<String, Object> latestDualReview(Long diffId) {
        // 只追加表查询：不拼 deleted = 0
        List<Map<String, Object>> list = rows("""
                SELECT * FROM wms_reconcile_review
                WHERE diff_id = ? AND action = 'REVIEW' AND dual_check = 1
                ORDER BY id DESC LIMIT 1
                """, diffId);
        if (list.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "未找到双人复核记录");
        return list.get(0);
    }

    private long appendReview(Long diffId, String diffNo, String action, String submitBy, String reviewerBy,
                              int dualCheck, String reasonCode, String comment, String evidenceJson, String requestId) {
        long id = IdWorker.getId();
        jdbcTemplate.update("""
                INSERT INTO wms_reconcile_review
                  (id, review_no, diff_id, diff_no, action, submit_by, reviewer_by, dual_check,
                   reason_code, comment, evidence_json, request_id, create_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, nextNo("V61-RV"), diffId, diffNo, action, submitBy, reviewerBy, dualCheck,
                reasonCode, truncate(comment), evidenceJson, trimToNull(requestId), operator());
        return id;
    }

    private void assertScope(Long warehouseId, Long ownerId, boolean write) {
        if (warehouseId != null) {
            if (write) warehouseScopeGuard.assertWriteWarehouse(warehouseId);
            else warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        }
        if (ownerId != null) {
            if (write) ownerScopeGuard.assertOwnerAllowed(ownerId);
            else ownerScopeGuard.assertQueryAllowed(ownerId);
        }
    }

    private List<Map<String, Object>> queryInventory(Long warehouseId, Long ownerId, Long skuId,
                                                     Long locationId, String batchNo) {
        StringBuilder sql = new StringBuilder("""
                SELECT i.id, i.warehouse_id, i.owner_id, i.sku_id, i.location_id, i.batch_no,
                       i.qty_on_hand, i.qty_allocated, i.qty_locked, i.qty_available
                FROM wms_inventory.wms_inventory i
                WHERE i.deleted = 0
                """);
        List<Object> args = new ArrayList<>();
        if (warehouseId != null) { sql.append(" AND i.warehouse_id = ? "); args.add(warehouseId); }
        if (ownerId != null) { sql.append(" AND i.owner_id = ? "); args.add(ownerId); }
        if (skuId != null) { sql.append(" AND i.sku_id = ? "); args.add(skuId); }
        if (locationId != null) { sql.append(" AND i.location_id = ? "); args.add(locationId); }
        appendText(sql, args, "i.batch_no", batchNo, true);
        appendOwnerScope(sql, "i.owner_id", false);
        appendWarehouseScope(sql, "i.warehouse_id", false);
        sql.append(" ORDER BY i.id");
        return rows(sql.toString(), args.toArray());
    }

    private Map<String, Map<String, Object>> latestSnapshotMap(Long warehouseId, Long ownerId, String batchNo) {
        // 基线只取「最近一次 0 差异 FINISHED run」的快照：异常 run 的快照本身带偏差，
        // 若拿它当基线，修复后的复扫会反过来报出「反向差异」。用 MAX(id) 避开 captured_at 同秒精度问题。
        StringBuilder sql = new StringBuilder("""
                SELECT s.warehouse_id, s.owner_id, s.sku_id, s.location_id, s.available, s.captured_at, s.id
                FROM wms_inventory_snapshot s
                JOIN wms_reconcile_run r ON r.id = s.run_id AND r.diff_count = 0 AND r.status = 'FINISHED'
                JOIN (
                  SELECT s2.warehouse_id, s2.owner_id, s2.sku_id, s2.location_id, MAX(s2.id) AS mx_id
                  FROM wms_inventory_snapshot s2
                  JOIN wms_reconcile_run r2 ON r2.id = s2.run_id AND r2.diff_count = 0 AND r2.status = 'FINISHED'
                  WHERE s2.deleted = 0
                """);
        List<Object> args = new ArrayList<>();
        if (warehouseId != null) { sql.append(" AND s2.warehouse_id = ? "); args.add(warehouseId); }
        if (ownerId != null) { sql.append(" AND s2.owner_id = ? "); args.add(ownerId); }
        appendText(sql, args, "s2.batch_no", batchNo, true);
        sql.append("""
                  GROUP BY s2.warehouse_id, s2.owner_id, s2.sku_id, s2.location_id
                ) m ON m.warehouse_id = s.warehouse_id AND m.owner_id = s.owner_id
                   AND m.sku_id = s.sku_id AND m.location_id = s.location_id AND m.mx_id = s.id
                WHERE s.deleted = 0
                """);
        appendText(sql, args, "s.batch_no", batchNo, true);
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        if (allowedOwners != null) {
            if (allowedOwners.isEmpty()) sql.append(" AND 1 = 0 ");
            else sql.append(" AND s.owner_id IN (")
                    .append(allowedOwners.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
        }
        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        if (allowedWhs != null) {
            if (allowedWhs.isEmpty()) sql.append(" AND 1 = 0 ");
            else sql.append(" AND s.warehouse_id IN (")
                    .append(allowedWhs.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
        }
        sql.append(" ORDER BY s.id DESC");
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows(sql.toString(), args.toArray())) {
            String key = dimKey(r.get("warehouseId"), r.get("ownerId"), r.get("skuId"), r.get("locationId"));
            out.putIfAbsent(key, r);
        }
        return out;
    }

    private Map<String, Map<String, Object>> inventoryGroups(Long warehouseId, Long ownerId, String batchNo) {
        StringBuilder sql = new StringBuilder("""
                SELECT i.warehouse_id, i.owner_id, i.sku_id, i.location_id,
                       SUM(i.qty_on_hand) AS on_hand, SUM(i.qty_allocated) AS allocated,
                       SUM(i.qty_locked) AS locked, SUM(i.qty_available) AS available,
                       MIN(i.batch_no) AS batch_no, MIN(i.id) AS inventory_id
                FROM wms_inventory.wms_inventory i
                WHERE i.deleted = 0
                """);
        List<Object> args = new ArrayList<>();
        if (warehouseId != null) { sql.append(" AND i.warehouse_id = ? "); args.add(warehouseId); }
        if (ownerId != null) { sql.append(" AND i.owner_id = ? "); args.add(ownerId); }
        appendText(sql, args, "i.batch_no", batchNo, true);
        appendOwnerScope(sql, "i.owner_id", false);
        appendWarehouseScope(sql, "i.warehouse_id", false);
        sql.append("""
                GROUP BY i.warehouse_id, i.owner_id, i.sku_id, i.location_id
                ORDER BY i.warehouse_id, i.owner_id, i.sku_id, i.location_id
                """);
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows(sql.toString(), args.toArray())) {
            out.put(dimKey(r.get("warehouseId"), r.get("ownerId"), r.get("skuId"), r.get("locationId")), r);
        }
        return out;
    }

    private Map<String, Map<String, Object>> txnGroups(Long warehouseId, Long ownerId, String batchNo) {
        StringBuilder sql = new StringBuilder("""
                SELECT x.warehouse_id, x.owner_id, x.sku_id, x.location_id,
                       SUM(x.qty_change) AS txn_sum, MAX(x.baseline) AS baseline, COUNT(*) AS txn_rows,
                       MAX(CASE WHEN x.rn_desc = 1 THEN x.txn_after END) AS txn_after
                FROM (
                  SELECT t.warehouse_id, t.owner_id, t.sku_id, t.location_id, t.qty_change,
                         FIRST_VALUE(t.qty_before) OVER (
                           PARTITION BY t.warehouse_id, t.owner_id, t.sku_id, t.location_id
                           ORDER BY t.id ASC
                         ) AS baseline,
                         ROW_NUMBER() OVER (
                           PARTITION BY t.warehouse_id, t.owner_id, t.sku_id, t.location_id
                           ORDER BY t.id DESC
                         ) AS rn_desc,
                         LAST_VALUE(t.qty_after) OVER (
                           PARTITION BY t.warehouse_id, t.owner_id, t.sku_id, t.location_id
                           ORDER BY t.id ASC
                           ROWS BETWEEN UNBOUNDED PRECEDING AND UNBOUNDED FOLLOWING
                         ) AS txn_after
                  FROM wms_inventory.wms_inventory_txn t
                  WHERE t.deleted = 0
                """);
        List<Object> args = new ArrayList<>();
        if (warehouseId != null) { sql.append(" AND t.warehouse_id = ? "); args.add(warehouseId); }
        if (ownerId != null) { sql.append(" AND t.owner_id = ? "); args.add(ownerId); }
        appendText(sql, args, "t.batch_no", batchNo, true);
        appendOwnerScope(sql, "t.owner_id", false);
        appendWarehouseScope(sql, "t.warehouse_id", false);
        sql.append("""
                ) x
                GROUP BY x.warehouse_id, x.owner_id, x.sku_id, x.location_id
                """);
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        for (Map<String, Object> r : rows(sql.toString(), args.toArray())) {
            out.put(dimKey(r.get("warehouseId"), r.get("ownerId"), r.get("skuId"), r.get("locationId")), r);
        }
        return out;
    }

    /** 返回 {onHandGap, identityGap}：四维在库差额与可用量恒等式差额。 */
    private BigDecimal[] currentGaps(Long warehouseId, Long ownerId, Long skuId, Long locationId, Long beforeRunId) {
        List<Map<String, Object>> inv = rows("""
                SELECT SUM(qty_on_hand) AS on_hand, SUM(qty_allocated) AS allocated,
                       SUM(qty_locked) AS locked, SUM(qty_available) AS available
                FROM wms_inventory.wms_inventory
                WHERE deleted = 0 AND warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ?
                """, warehouseId, ownerId, skuId, locationId);
        BigDecimal onHand = inv.isEmpty() ? BigDecimal.ZERO : nz(inv.get(0).get("onHand"));
        BigDecimal allocated = inv.isEmpty() ? BigDecimal.ZERO : nz(inv.get(0).get("allocated"));
        BigDecimal locked = inv.isEmpty() ? BigDecimal.ZERO : nz(inv.get(0).get("locked"));
        BigDecimal available = inv.isEmpty() ? BigDecimal.ZERO : nz(inv.get(0).get("available"));
        Map<String, Object> txn = one("""
                SELECT qty_after FROM wms_inventory.wms_inventory_txn
                WHERE deleted = 0 AND warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ?
                ORDER BY id DESC LIMIT 1
                """, warehouseId, ownerId, skuId, locationId);
        BigDecimal identityGap = available.subtract(onHand.subtract(allocated).subtract(locked));
        // 与 runScan 同口径：流水链末端 qty_after 即流水视角账面量，避免冲销流水重复计基线
        BigDecimal onHandGap = txn == null ? BigDecimal.ZERO : onHand.subtract(nz(txn.get("qtyAfter")));
        // qty_available 为生成列，identityGap 恒为 0；占用/冻结漂移必须与「该差异工单所属 run 之前的干净基线快照」对比。
        // 只取 0 差异 FINISHED run 的快照，且用 run_id < beforeRunId（雪花 ID 单调递增）避开同秒精度问题。
        Map<String, Object> snap = beforeRunId == null ? null : one("""
                SELECT s.available FROM wms_inventory_snapshot s
                JOIN wms_reconcile_run r ON r.id = s.run_id AND r.diff_count = 0 AND r.status = 'FINISHED'
                WHERE s.deleted = 0 AND s.warehouse_id = ? AND s.owner_id = ? AND s.sku_id = ? AND s.location_id = ?
                  AND r.id < ?
                ORDER BY s.id DESC LIMIT 1
                """, warehouseId, ownerId, skuId, locationId, beforeRunId);
        BigDecimal snapGap = snap == null ? BigDecimal.ZERO : available.subtract(nz(snap.get("available")));
        return new BigDecimal[]{onHandGap, identityGap.signum() != 0 ? identityGap : snapGap};
    }

    private static String dimKey(Object wh, Object owner, Object sku, Object loc) {
        return String.valueOf(wh) + "|" + owner + "|" + sku + "|" + loc;
    }

    private void appendDimFilters(StringBuilder where, List<Object> args, String alias, Map<String, Object> b) {
        if (lng(b, "warehouseId") != null) {
            assertScope(lng(b, "warehouseId"), null, false);
            where.append(" AND ").append(alias).append(".warehouse_id = ? ");
            args.add(lng(b, "warehouseId"));
        }
        if (lng(b, "ownerId") != null) {
            assertScope(null, lng(b, "ownerId"), false);
            where.append(" AND ").append(alias).append(".owner_id = ? ");
            args.add(lng(b, "ownerId"));
        }
        if (lng(b, "skuId") != null) {
            where.append(" AND ").append(alias).append(".sku_id = ? ");
            args.add(lng(b, "skuId"));
        }
        if (lng(b, "locationId") != null) {
            where.append(" AND ").append(alias).append(".location_id = ? ");
            args.add(lng(b, "locationId"));
        }
    }

    private void appendOwnerScope(StringBuilder where, String col, boolean nullable) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        String ids = allowed.stream().map(String::valueOf).collect(Collectors.joining(","));
        if (nullable) where.append(" AND (").append(col).append(" IS NULL OR ").append(col).append(" IN (").append(ids).append(")) ");
        else where.append(" AND ").append(col).append(" IN (").append(ids).append(") ");
    }

    private void appendWarehouseScope(StringBuilder where, String col, boolean nullable) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        String ids = allowed.stream().map(String::valueOf).collect(Collectors.joining(","));
        if (nullable) where.append(" AND (").append(col).append(" IS NULL OR ").append(col).append(" IN (").append(ids).append(")) ");
        else where.append(" AND ").append(col).append(" IN (").append(ids).append(") ");
    }

    private void appendOwnerScopeNullable(StringBuilder where, String col) {
        appendOwnerScope(where, col, true);
    }

    private void appendWarehouseScopeNullable(StringBuilder where, String col) {
        appendWarehouseScope(where, col, true);
    }

    private void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        if (!StringUtils.hasText(v)) return;
        where.append(" AND ").append(col);
        if (like) { where.append(" LIKE ? "); args.add("%" + v.trim() + "%"); }
        else { where.append(" = ? "); args.add(v.trim()); }
    }

    /**
     * 幂等先于业务校验：先 beginOrReplay 判回放，再做状态/范围/数量校验；
     * 失败手工删 wms_request_log 占位再抛，重放带 replayed=true。
     */
    private Map<String, Object> idempotent(String requestId, String action, Supplier<Map<String, Object>> work) {
        if (!StringUtils.hasText(requestId)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 必填");
        }
        String key = requestId.trim();
        Map<String, Object> replay = idempotentService.beginOrReplay(key, action, "");
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>(replay);
            out.put("replayed", true);
            return out;
        }
        try {
            Map<String, Object> result = work.get();
            idempotentService.finish(key, result);
            return result;
        } catch (RuntimeException e) {
            try {
                jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", key);
            } catch (RuntimeException ignored) {
                // 清理失败不掩盖业务异常
            }
            throw e;
        }
    }

    private static String csvCell(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v);
        if (s.contains(",") || s.contains("\"") || s.contains("\n") || s.contains("\r")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static String json(Object o) {
        if (o == null) return null;
        if (o instanceof String s) return s;
        try { return MAPPER.writeValueAsString(o); }
        catch (Exception e) { return String.valueOf(o); }
    }

    private static Map<String, Object> parseMap(String json) {
        if (!StringUtils.hasText(json)) return Map.of();
        try { return MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {}); }
        catch (Exception e) { return Map.of(); }
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() <= 1000 ? s : s.substring(0, 1000);
    }

    private static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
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

    private static int intOf(Object v, int fallback) {
        if (v == null) return fallback;
        try { return Integer.parseInt(String.valueOf(v).trim()); }
        catch (NumberFormatException e) { return fallback; }
    }

    private static BigDecimal nz(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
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
        return list.isEmpty() ? null : rows(list).get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return rows(jdbcTemplate.queryForList(sql, args));
    }

    private static List<Map<String, Object>> rows(List<Map<String, Object>> raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object val = e.getValue();
                if (val == null) { row.put(key, null); continue; }
                if ("id".equals(key) || key.endsWith("Id")) val = String.valueOf(val);
                else if (val instanceof BigDecimal bd) val = plain(bd);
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
            if (c == '_') up = true;
            else if (up) { sb.append(Character.toUpperCase(c)); up = false; }
            else sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1 : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return 10;
        return Math.min(200, Math.max(1, Integer.parseInt(String.valueOf(v).trim())));
    }

    private static Map<String, Object> pageResult(int total, int pageNum, int pageSize, List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }
}
