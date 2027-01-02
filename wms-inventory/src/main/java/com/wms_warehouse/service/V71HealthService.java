package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V7.1 库存健康度与补货建议。
 *
 * <p><b>数据源与事务约定</b>：本服务<b>不加 @DS、不加 @Transactional</b>——两张新表全在主库 wms_warehouse；
 * 读库存显式限定 {@code wms_inventory.wms_inventory} 与 {@code wms_inventory.wms_inventory_txn}，
 * 账实差异取 V6.1 {@code wms_reconcile_diff} 未闭环差异。
 *
 * <p><b>铁律</b>：本包<b>不改任何库存数量</b>（无 UPDATE wms_inventory 的 qty_*、无库存流水写入）；
 * 补货建议确认只经 {@link V53OpsService#insertReplenishTask} 生成 CREATED 补货任务单，
 * 不自动执行补货、不移动库存。
 *
 * <p><b>幂等</b>：健康度重算/建议生成/建议确认/建议驳回四个写端点均 requestId 幂等
 * （重放返回 {@code replayed=true}）；健康度快照按 (snapshot_date, warehouse_id, sku_id) 唯一，
 * 同日重算覆盖旧值不留重复行；补货建议按 (advice_date, warehouse_id, sku_id) 唯一，重复生成幂等。
 *
 * <p><b>评分口径</b>：{@link #CALIBER} 是唯一真源，接口响应体 {@code caliber} 字段与快照 caliber 列同文案。
 */
@Service
public class V71HealthService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    /** 出库流水类型（与 V3.2/V7.0 出库口径保持一致，避免与单据表分裂）。 */
    private static final String TXN_OUT = "'PICK','SHIP','OUTBOUND'";
    /** 临期判定窗口：到期日在 N 天内计入临期占比。 */
    private static final int EXPIRY_SOON_DAYS = 30;
    private static final BigDecimal DAYS_NO_MOVEMENT = new BigDecimal("9999");

    /** F-01 评分口径唯一真源（接口 caliber 与快照 caliber 列同文案）。 */
    private static final String CALIBER = "score=100-呆滞扣分-临期扣分-周转扣分-账实扣分；"
            + "呆滞天数=DATEDIFF(快照日,MIN(COALESCE(production_date,DATE(create_time))))，≥90天-25/≥60天-15/≥30天-8；"
            + "临期占比=" + EXPIRY_SOON_DAYS + "天内到期在库量/在库量，≥20%-25/≥10%-15/≥5%-8；"
            + "周转天数=可用量/(近N天出库量/N)，无出库-20，≥120天-25/≥60天-15/≥30天-8；"
            + "账实差异=V6.1 wms_reconcile_diff 未闭环 SUM(ABS(avail_diff))，差异率≥5%-25/≥1%-15/>0-8；"
            + "等级 80-100 HEALTHY / 60-79 WATCH / 0-59 RISK；数据源 wms_inventory.wms_inventory 与 wms_inventory.wms_inventory_txn，本包不改库存数量";

    /** 补货建议生成口径。 */
    private static final String ADVICE_CALIBER = "安全库存=ceil(近N天出库量/N)×安全天数；建议量=max(0,安全库存-仓库可用量)，仅缺口>0 生成；"
            + "来源：当日健康度等级为 WATCH/RISK 记 SCORE（评分驱动），HEALTHY 记 SHORTAGE（纯缺口驱动）；"
            + "按 (建议日,仓库,SKU) 唯一，重复生成幂等；确认只生成 wms_replenish_task(CREATED)，不执行补货、不改库存数量";

    private static final Map<String, Map<String, Object>> GRADES = Map.of(
            "HEALTHY", Map.of("label", "健康", "type", "success"),
            "WATCH", Map.of("label", "需关注", "type", "warning"),
            "RISK", Map.of("label", "风险", "type", "danger"));

    private static final Map<String, Map<String, Object>> ADVICE_STATUS = Map.of(
            "NEW", Map.of("label", "待确认", "type", "warning"),
            "CONFIRMED", Map.of("label", "已确认", "type", "success"),
            "REJECTED", Map.of("label", "已驳回", "type", "info"));

    private static final Map<String, String> ADVICE_SOURCES = Map.of(
            "SCORE", "健康度评分驱动",
            "SHORTAGE", "安全库存缺口");

    /** 建议状态机：仅 NEW 可跃迁到 CONFIRMED / REJECTED。 */
    private static final Map<String, String> ADVICE_TRANSITIONS = Map.of(
            "NEW", "CONFIRMED");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsIdempotentService idempotentService;
    @Autowired
    private V53OpsService v53OpsService;

    // ==================== F-00 元数据与枚举 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("grades", GRADES);
        enums.put("adviceStatuses", ADVICE_STATUS);
        enums.put("adviceSources", ADVICE_SOURCES);
        enums.put("adviceTransitions", ADVICE_TRANSITIONS);
        enums.put("scoreRules", List.of(
                Map.of("item", "呆滞天数", "rule", "≥90天 -25 / ≥60天 -15 / ≥30天 -8", "weight", 25),
                Map.of("item", "临期占比", "rule", "≥20% -25 / ≥10% -15 / ≥5% -8", "weight", 25),
                Map.of("item", "周转天数", "rule", "无出库 -20 / ≥120天 -25 / ≥60天 -15 / ≥30天 -8", "weight", 25),
                Map.of("item", "账实差异率", "rule", "≥5% -25 / ≥1% -15 / >0 -8", "weight", 25)));
        out.put("enums", enums);
        out.put("caliber", CALIBER);
        out.put("adviceCaliber", ADVICE_CALIBER);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        out.put("warehouses", warehouses);
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        out.put("owners", owners);
        out.put("skus", rows("SELECT id, sku_code, sku_name FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL"
                : allowedWhs.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("ownerScope", allowedOwners == null ? "ALL"
                : allowedOwners.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("currentUser", operator());
        out.put("version", "V7.1");
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== F-01 库存健康度评分（只读计算，不落库） ====================

    public Map<String, Object> healthCalc(Map<String, Object> body) {
        String date = requireDate(body);
        int windowDays = windowDays(body);
        Long warehouseId = lng(body, "warehouseId");
        Long skuId = lng(body, "skuId");
        assertScope(warehouseId, null, false);
        List<Map<String, Object>> computed = computeHealth(date, windowDays, warehouseId, skuId);
        List<Map<String, Object>> views = new ArrayList<>();
        for (Map<String, Object> r : computed) views.add(healthView(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotDate", date);
        out.put("windowDays", windowDays);
        out.put("expirySoonDays", EXPIRY_SOON_DAYS);
        out.put("caliber", CALIBER);
        out.put("sourceTables", List.of("wms_inventory.wms_inventory", "wms_inventory.wms_inventory_txn", "wms_reconcile_diff"));
        out.put("total", views.size());
        out.put("gradeSummary", gradeSummary(computed));
        out.put("rows", views);
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== F-02 健康度快照（按日幂等重算） ====================

    public Map<String, Object> healthSnapshotRecalc(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V71_HEALTH_SNAPSHOT_RECALC", () -> {
            String date = requireDate(body);
            int windowDays = windowDays(body);
            Long warehouseId = lng(body, "warehouseId");
            Long skuId = lng(body, "skuId");
            assertScope(warehouseId, null, true);
            List<Map<String, Object>> computed = computeHealth(date, windowDays, warehouseId, skuId);
            int inserted = 0;
            int recomputed = 0;
            for (Map<String, Object> r : computed) {
                long id = IdWorker.getId();
                int n = update("""
                        INSERT INTO wms_inventory_health_snapshot
                          (id, snapshot_date, warehouse_id, owner_id, sku_id, on_hand, available, out_qty, avg_daily_out,
                           slow_moving_days, near_expiry_ratio, turnover_days, reconcile_diff, score, grade, caliber,
                           request_id, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON DUPLICATE KEY UPDATE
                          owner_id = VALUES(owner_id), on_hand = VALUES(on_hand), available = VALUES(available),
                          out_qty = VALUES(out_qty), avg_daily_out = VALUES(avg_daily_out),
                          slow_moving_days = VALUES(slow_moving_days), near_expiry_ratio = VALUES(near_expiry_ratio),
                          turnover_days = VALUES(turnover_days), reconcile_diff = VALUES(reconcile_diff),
                          score = VALUES(score), grade = VALUES(grade), caliber = VALUES(caliber),
                          request_id = VALUES(request_id), update_by = VALUES(update_by), update_time = NOW(), deleted = 0
                        """, id, date, toLong(r.get("warehouseId")), toLong(r.get("ownerId")), toLong(r.get("skuId")),
                        r.get("onHand"), r.get("available"), r.get("outQty"), r.get("avgDailyOut"),
                        r.get("slowMovingDays"), r.get("nearExpiryRatio"), r.get("turnoverDays"), r.get("reconcileDiff"),
                        r.get("score"), r.get("grade"), CALIBER, trimToNull(str(body, "requestId")), operator(), operator());
                // MySQL INSERT ... ON DUPLICATE KEY UPDATE：插入=1，覆盖=2
                if (n == 2) recomputed++;
                else inserted++;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("snapshotDate", date);
            out.put("windowDays", windowDays);
            out.put("warehouseId", warehouseId == null ? null : String.valueOf(warehouseId));
            out.put("generatedCount", computed.size());
            out.put("insertedCount", inserted);
            out.put("recomputedCount", recomputed);
            out.put("gradeSummary", gradeSummary(computed));
            out.put("caliber", CALIBER);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    public Map<String, Object> healthSnapshotPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Long warehouseId = lng(body, "warehouseId");
        Long skuId = lng(body, "skuId");
        assertScope(warehouseId, null, false);
        appendText(where, args, "s.snapshot_date", dateOf(body, "snapshotDate"), false);
        appendText(where, args, "s.snapshot_date >=", dateOf(body, "snapshotDateFrom"), false);
        appendText(where, args, "s.snapshot_date <=", dateOf(body, "snapshotDateTo"), false);
        appendText(where, args, "s.grade", str(body, "grade"), false);
        if (warehouseId != null) { where.append(" AND s.warehouse_id = ? "); args.add(warehouseId); }
        if (skuId != null) { where.append(" AND s.sku_id = ? "); args.add(skuId); }
        if (lng(body, "ownerId") != null) {
            assertScope(null, lng(body, "ownerId"), false);
            where.append(" AND s.owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        if (lng(body, "scoreMax") != null) { where.append(" AND s.score <= ? "); args.add(lng(body, "scoreMax")); }
        if (lng(body, "scoreMin") != null) { where.append(" AND s.score >= ? "); args.add(lng(body, "scoreMin")); }
        appendWarehouseScope(where, "s.warehouse_id", false);
        appendOwnerScope(where, "s.owner_id", false);
        String base = " FROM wms_inventory_health_snapshot s ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("""
                SELECT s.*, (SELECT k.sku_code FROM wms_sku k WHERE k.id = s.sku_id) sku_code,
                       (SELECT k.sku_name FROM wms_sku k WHERE k.id = s.sku_id) sku_name,
                       (SELECT w.warehouse_name FROM wms_warehouse w WHERE w.id = s.warehouse_id) warehouse_name,
                       (SELECT o.owner_name FROM wms_owner o WHERE o.id = s.owner_id) owner_name
                """ + base + where + " ORDER BY s.snapshot_date DESC, s.score ASC, s.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), records);
    }

    /** F-02 趋势对比：按快照日聚合平均分与等级分布，并给出最近两日的对比增量。 */
    public Map<String, Object> healthTrend(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        Long skuId = lng(body, "skuId");
        assertScope(warehouseId, null, false);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        int days = intParam(body, "days", 7, 0, 365);
        if (days > 0) {
            where.append(" AND snapshot_date >= DATE_SUB(CURDATE(), INTERVAL ? DAY) ");
            args.add(days);
        }
        if (warehouseId != null) { where.append(" AND warehouse_id = ? "); args.add(warehouseId); }
        if (skuId != null) { where.append(" AND sku_id = ? "); args.add(skuId); }
        appendWarehouseScope(where, "warehouse_id", false);
        appendOwnerScope(where, "owner_id", false);
        List<Map<String, Object>> trend = rows("""
                SELECT DATE_FORMAT(snapshot_date, '%Y-%m-%d') AS snapshot_date, COUNT(*) AS sku_count,
                       ROUND(AVG(score), 2) AS avg_score,
                       SUM(CASE WHEN grade = 'HEALTHY' THEN 1 ELSE 0 END) AS healthy_count,
                       SUM(CASE WHEN grade = 'WATCH' THEN 1 ELSE 0 END) AS watch_count,
                       SUM(CASE WHEN grade = 'RISK' THEN 1 ELSE 0 END) AS risk_count
                FROM wms_inventory_health_snapshot """ + where + """
                GROUP BY snapshot_date ORDER BY snapshot_date
                """, args.toArray());
        Map<String, Object> compare = new LinkedHashMap<>();
        if (trend.size() >= 2) {
            Map<String, Object> prev = trend.get(trend.size() - 2);
            Map<String, Object> last = trend.get(trend.size() - 1);
            compare.put("fromDate", prev.get("snapshotDate"));
            compare.put("toDate", last.get("snapshotDate"));
            compare.put("avgScoreDelta", plain(scale2(nz(last.get("avgScore")).subtract(nz(prev.get("avgScore"))))));
            compare.put("riskCountDelta", intOf(last.get("riskCount"), 0) - intOf(prev.get("riskCount"), 0));
            compare.put("watchCountDelta", intOf(last.get("watchCount"), 0) - intOf(prev.get("watchCount"), 0));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("days", days);
        out.put("warehouseId", warehouseId == null ? null : String.valueOf(warehouseId));
        out.put("skuId", skuId == null ? null : String.valueOf(skuId));
        out.put("trend", trend);
        out.put("compare", compare);
        out.put("caliber", CALIBER);
        return out;
    }

    // ==================== F-03 补货建议（安全库存缺口，幂等生成） ====================

    public Map<String, Object> adviceGenerate(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V71_ADVICE_GENERATE", () -> {
            String date = requireDate(body);
            int windowDays = windowDays(body);
            int safetyDays = intParam(body, "safetyDays", 7, 1, 90);
            Long warehouseId = lng(body, "warehouseId");
            Long skuId = lng(body, "skuId");
            assertScope(warehouseId, null, true);
            List<Map<String, Object>> computed = computeHealth(date, windowDays, warehouseId, skuId);
            List<Map<String, Object>> created = new ArrayList<>();
            int skipped = 0;
            for (Map<String, Object> r : computed) {
                BigDecimal available = nz(r.get("available"));
                BigDecimal avgDailyOut = nz(r.get("avgDailyOut"));
                BigDecimal safetyStock = avgDailyOut.multiply(BigDecimal.valueOf(safetyDays)).setScale(3, RoundingMode.CEILING);
                BigDecimal gap = safetyStock.subtract(available);
                if (gap.signum() <= 0) { skipped++; continue; }
                Long wh = toLong(r.get("warehouseId"));
                Long ownerId = toLong(r.get("ownerId"));
                Long sku = toLong(r.get("skuId"));
                if (ownerId == null || ownerId == 0L) { skipped++; continue; }
                Map<String, Object> exists = one("""
                        SELECT id FROM wms_replenish_advice
                        WHERE advice_date = ? AND warehouse_id = ? AND sku_id = ? AND deleted = 0
                        """, date, wh, sku);
                if (exists != null) { skipped++; continue; }
                String source = "HEALTHY".equals(r.get("grade")) ? "SHORTAGE" : "SCORE";
                long id = IdWorker.getId();
                String adviceNo = nextNo("RA");
                update("""
                        INSERT INTO wms_replenish_advice
                          (id, advice_no, advice_date, warehouse_id, owner_id, sku_id, available_qty, safety_stock,
                           suggest_qty, source, status, caliber, request_id, remark, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NEW', ?, ?, ?, ?, ?)
                        """, id, adviceNo, date, wh, ownerId, sku, available, safetyStock, gap.setScale(3, RoundingMode.CEILING),
                        source, ADVICE_CALIBER, trimToNull(str(body, "requestId")),
                        "安全库存缺口生成：日均出库 " + plain(avgDailyOut) + " × 安全天数 " + safetyDays
                                + "，可用量 " + plain(available) + "，健康度等级 " + r.get("grade"),
                        operator(), operator());
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", String.valueOf(id));
                item.put("adviceNo", adviceNo);
                item.put("warehouseId", String.valueOf(wh));
                item.put("ownerId", String.valueOf(ownerId));
                item.put("skuId", String.valueOf(sku));
                item.put("availableQty", plain(available));
                item.put("safetyStock", plain(safetyStock));
                item.put("suggestQty", plain(gap.setScale(3, RoundingMode.CEILING)));
                item.put("source", source);
                item.put("status", "NEW");
                item.put("grade", r.get("grade"));
                created.add(item);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("adviceDate", date);
            out.put("windowDays", windowDays);
            out.put("safetyDays", safetyDays);
            out.put("generatedCount", created.size());
            out.put("skippedCount", skipped);
            out.put("rows", created);
            out.put("caliber", ADVICE_CALIBER);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    public Map<String, Object> advicePage(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        assertScope(warehouseId, null, false);
        StringBuilder where = new StringBuilder(" WHERE a.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "a.advice_no", str(body, "adviceNo"), true);
        appendText(where, args, "a.status", str(body, "status"), false);
        appendText(where, args, "a.source", str(body, "source"), false);
        appendText(where, args, "a.advice_date", dateOf(body, "adviceDate"), false);
        if (warehouseId != null) { where.append(" AND a.warehouse_id = ? "); args.add(warehouseId); }
        if (lng(body, "skuId") != null) { where.append(" AND a.sku_id = ? "); args.add(lng(body, "skuId")); }
        if (lng(body, "ownerId") != null) {
            assertScope(null, lng(body, "ownerId"), false);
            where.append(" AND a.owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendWarehouseScope(where, "a.warehouse_id", false);
        appendOwnerScope(where, "a.owner_id", false);
        String base = " FROM wms_replenish_advice a ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("""
                SELECT a.*, (SELECT k.sku_code FROM wms_sku k WHERE k.id = a.sku_id) sku_code,
                       (SELECT k.sku_name FROM wms_sku k WHERE k.id = a.sku_id) sku_name,
                       (SELECT w.warehouse_name FROM wms_warehouse w WHERE w.id = a.warehouse_id) warehouse_name,
                       (SELECT o.owner_name FROM wms_owner o WHERE o.id = a.owner_id) owner_name
                """ + base + where + " ORDER BY a.advice_date DESC, a.suggest_qty DESC, a.id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), records);
    }

    // ==================== F-04 建议确认闭环（只生成补货任务，不执行补货） ====================

    public Map<String, Object> adviceConfirm(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V71_ADVICE_CONFIRM", () -> {
            Long adviceId = requireAdviceId(body);
            Map<String, Object> a = requireAdvice(adviceId, true);
            assertTransition(String.valueOf(a.get("status")), "CONFIRMED");
            Long wh = toLong(a.get("warehouseId"));
            Long ownerId = toLong(a.get("ownerId"));
            Long skuId = toLong(a.get("skuId"));
            // 源库位：该仓该 SKU 可移库量（在库-锁定）最大的库存行；V5.3 补货口径校验沿用同一算式
            Map<String, Object> src = one("""
                    SELECT id, location_id, batch_no, qty_on_hand, qty_locked,
                           (qty_on_hand - qty_locked) AS movable
                    FROM wms_inventory.wms_inventory
                    WHERE deleted = 0 AND warehouse_id = ? AND owner_id = ? AND sku_id = ?
                      AND (qty_on_hand - qty_locked) > 0
                    ORDER BY (qty_on_hand - qty_locked) DESC, id
                    LIMIT 1
                    """, wh, ownerId, skuId);
            if (src == null) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "仓库 " + wh + " 下 SKU " + skuId + " 无可用库存行，无法生成补货任务（建议先入库或驳回该建议）");
            }
            Long fromLocationId = lng(body, "fromLocationId") != null ? lng(body, "fromLocationId") : toLong(src.get("locationId"));
            Long toLocationId = lng(body, "toLocationId");
            if (toLocationId == null) {
                Map<String, Object> to = one("""
                        SELECT id FROM wms_location
                        WHERE deleted = 0 AND warehouse_id = ? AND id <> ? AND status = 1
                        ORDER BY id LIMIT 1
                        """, wh, fromLocationId);
                if (to == null) {
                    throw new BusinessException(BizCode.BIZ_FAIL,
                            "仓库 " + wh + " 下无第二个可用库位作为补货目标库位，请先维护库位主数据");
                }
                toLocationId = toLong(to.get("id"));
            }
            BigDecimal suggest = nz(a.get("suggestQty"));
            BigDecimal movable = nz(src.get("movable"));
            BigDecimal planQty = suggest.min(movable).setScale(3, RoundingMode.DOWN);
            if (planQty.signum() <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "建议补货量与源库位可移库量均不足，无法生成补货任务");
            }
            String batchNo = src.get("batchNo") == null ? null : String.valueOf(src.get("batchNo"));
            Map<String, Object> task = v53OpsService.insertReplenishTask(ownerId, wh, skuId, batchNo,
                    fromLocationId, toLocationId, planQty, "MANUAL",
                    "V7.1 补货建议确认：" + a.get("adviceNo"), trimToNull(str(body, "requestId")));
            int n = update("""
                    UPDATE wms_replenish_advice
                    SET status = 'CONFIRMED', confirm_by = ?, confirm_at = NOW(), task_id = ?, task_no = ?,
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'NEW' AND deleted = 0
                    """, operator(), toLong(task.get("id")), task.get("taskNo"), operator(), adviceId);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "补货建议状态已被并发修改，请刷新后重试");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("adviceId", String.valueOf(adviceId));
            out.put("adviceNo", a.get("adviceNo"));
            out.put("status", "CONFIRMED");
            out.put("confirmBy", operator());
            out.put("taskId", task.get("id"));
            out.put("taskNo", task.get("taskNo"));
            out.put("taskStatus", task.get("status"));
            out.put("planQty", plain(planQty));
            out.put("suggestQty", plain(suggest));
            out.put("qtyLimited", suggest.compareTo(movable) > 0);
            out.put("fromLocationId", String.valueOf(fromLocationId));
            out.put("toLocationId", String.valueOf(toLocationId));
            out.put("batchNo", batchNo);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    public Map<String, Object> adviceReject(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V71_ADVICE_REJECT", () -> {
            Long adviceId = requireAdviceId(body);
            Map<String, Object> a = requireAdvice(adviceId, true);
            assertTransition(String.valueOf(a.get("status")), "REJECTED");
            String rejectReason = str(body, "rejectReason");
            if (!StringUtils.hasText(rejectReason)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "驳回必须填写原因（rejectReason）");
            }
            int n = update("""
                    UPDATE wms_replenish_advice
                    SET status = 'REJECTED', reject_reason = ?, confirm_by = ?, confirm_at = NOW(),
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'NEW' AND deleted = 0
                    """, truncate(rejectReason, 255), operator(), operator(), adviceId);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "补货建议状态已被并发修改，请刷新后重试");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("adviceId", String.valueOf(adviceId));
            out.put("adviceNo", a.get("adviceNo"));
            out.put("status", "REJECTED");
            out.put("rejectReason", rejectReason);
            out.put("confirmBy", operator());
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    // ==================== F-05 只读看板与 CSV 导出 ====================

    public Map<String, Object> boardDashboard(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        assertScope(warehouseId, null, false);
        int topN = intParam(body, "topN", 10, 1, 100);
        String date = dateOf(body, "snapshotDate");
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (!StringUtils.hasText(date)) {
            String maxDate = jdbcTemplate.queryForObject(
                    "SELECT DATE_FORMAT(MAX(snapshot_date), '%Y-%m-%d') FROM wms_inventory_health_snapshot WHERE deleted = 0",
                    String.class);
            date = StringUtils.hasText(maxDate) ? maxDate : LocalDate.now().format(DATE_FMT);
        }
        where.append(" AND snapshot_date = ? ");
        args.add(date);
        if (warehouseId != null) { where.append(" AND warehouse_id = ? "); args.add(warehouseId); }
        appendWarehouseScope(where, "warehouse_id", false);
        appendOwnerScope(where, "owner_id", false);
        List<Map<String, Object>> rawDist = rows("""
                SELECT grade, COUNT(*) AS sku_count, ROUND(AVG(score), 2) AS avg_score
                FROM wms_inventory_health_snapshot """ + where + """
                GROUP BY grade ORDER BY grade
                """, args.toArray());
        int skuTotal = rawDist.stream().mapToInt(m -> intOf(m.get("skuCount"), 0)).sum();
        List<Map<String, Object>> distribution = new ArrayList<>();
        for (String grade : List.of("HEALTHY", "WATCH", "RISK")) {
            Map<String, Object> hit = rawDist.stream()
                    .filter(m -> grade.equals(String.valueOf(m.get("grade")))).findFirst().orElse(null);
            int cnt = hit == null ? 0 : intOf(hit.get("skuCount"), 0);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("grade", grade);
            item.put("gradeLabel", GRADES.get(grade).get("label"));
            item.put("skuCount", cnt);
            item.put("ratio", skuTotal == 0 ? "0.00"
                    : scale2(BigDecimal.valueOf(cnt * 100L).divide(BigDecimal.valueOf(skuTotal), 4, RoundingMode.HALF_UP)).toPlainString());
            item.put("avgScore", hit == null ? "0" : plain(scale2(nz(hit.get("avgScore")))));
            distribution.add(item);
        }
        BigDecimal scoreSum = BigDecimal.ZERO;
        for (Map<String, Object> m : rawDist) {
            scoreSum = scoreSum.add(nz(m.get("avgScore")).multiply(BigDecimal.valueOf(intOf(m.get("skuCount"), 0))));
        }
        BigDecimal avgScore = skuTotal == 0 ? BigDecimal.ZERO
                : scoreSum.divide(BigDecimal.valueOf(skuTotal), 2, RoundingMode.HALF_UP);

        StringBuilder aw = new StringBuilder(" WHERE a.deleted = 0 AND a.status = 'NEW' AND a.suggest_qty > 0 ");
        List<Object> aargs = new ArrayList<>();
        if (warehouseId != null) { aw.append(" AND a.warehouse_id = ? "); aargs.add(warehouseId); }
        appendWarehouseScope(aw, "a.warehouse_id", false);
        appendOwnerScope(aw, "a.owner_id", false);
        List<Object> topArgs = new ArrayList<>(aargs);
        topArgs.add(topN);
        List<Map<String, Object>> topGaps = rows("""
                SELECT a.id, a.advice_no, a.advice_date, a.warehouse_id, a.owner_id, a.sku_id, a.available_qty,
                       a.safety_stock, a.suggest_qty, a.source, a.status,
                       (SELECT k.sku_code FROM wms_sku k WHERE k.id = a.sku_id) sku_code,
                       (SELECT k.sku_name FROM wms_sku k WHERE k.id = a.sku_id) sku_name,
                       (SELECT w.warehouse_name FROM wms_warehouse w WHERE w.id = a.warehouse_id) warehouse_name
                FROM wms_replenish_advice a """ + aw + """
                ORDER BY a.suggest_qty DESC, a.id DESC LIMIT ?
                """, topArgs.toArray());
        int newAdvice = count("SELECT COUNT(*) FROM wms_replenish_advice a " + aw, aargs.toArray());
        BigDecimal gapTotal = BigDecimal.ZERO;
        for (Map<String, Object> g : topGaps) gapTotal = gapTotal.add(nz(g.get("suggestQty")));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("snapshotDate", date);
        out.put("warehouseId", warehouseId == null ? null : String.valueOf(warehouseId));
        out.put("skuCount", skuTotal);
        out.put("avgScore", plain(scale2(avgScore)));
        out.put("distribution", distribution);
        out.put("topN", topN);
        out.put("topGaps", topGaps);
        out.put("newAdviceCount", newAdvice);
        out.put("topGapQtyTotal", plain(gapTotal));
        out.put("caliber", CALIBER);
        out.put("inventoryWrites", 0);
        return out;
    }

    public Map<String, Object> exportCsv(Map<String, Object> body) {
        String type = str(body, "type");
        Long warehouseId = lng(body, "warehouseId");
        assertScope(warehouseId, null, false);
        List<Map<String, Object>> data;
        List<String> headers;
        List<String> fields;
        StringBuilder where;
        List<Object> args = new ArrayList<>();
        switch (type == null ? "" : type) {
            case "health" -> {
                where = new StringBuilder(" WHERE deleted = 0 ");
                appendText(where, args, "snapshot_date", dateOf(body, "snapshotDate"), false);
                if (warehouseId != null) { where.append(" AND warehouse_id = ? "); args.add(warehouseId); }
                appendText(where, args, "grade", str(body, "grade"), false);
                appendWarehouseScope(where, "warehouse_id", false);
                appendOwnerScope(where, "owner_id", false);
                data = rows("SELECT * FROM wms_inventory_health_snapshot " + where
                        + " ORDER BY snapshot_date DESC, score ASC, id DESC LIMIT 5000", args.toArray());
                headers = List.of("快照日期", "仓库ID", "货主ID", "SKU ID", "在库量", "可用量", "近N天出库量",
                        "日均出库量", "呆滞天数", "临期占比%", "周转天数", "账实差异", "评分", "等级", "口径说明");
                fields = List.of("snapshotDate", "warehouseId", "ownerId", "skuId", "onHand", "available", "outQty",
                        "avgDailyOut", "slowMovingDays", "nearExpiryRatio", "turnoverDays", "reconcileDiff",
                        "score", "grade", "caliber");
            }
            case "advice" -> {
                where = new StringBuilder(" WHERE deleted = 0 ");
                appendText(where, args, "advice_date", dateOf(body, "adviceDate"), false);
                appendText(where, args, "status", str(body, "status"), false);
                appendText(where, args, "source", str(body, "source"), false);
                if (warehouseId != null) { where.append(" AND warehouse_id = ? "); args.add(warehouseId); }
                appendWarehouseScope(where, "warehouse_id", false);
                appendOwnerScope(where, "owner_id", false);
                data = rows("SELECT * FROM wms_replenish_advice " + where
                        + " ORDER BY advice_date DESC, suggest_qty DESC, id DESC LIMIT 5000", args.toArray());
                headers = List.of("建议单号", "建议日期", "仓库ID", "货主ID", "SKU ID", "可用量", "安全库存",
                        "建议补货量", "来源", "状态", "确认人", "确认时间", "驳回原因", "补货任务号", "口径说明");
                fields = List.of("adviceNo", "adviceDate", "warehouseId", "ownerId", "skuId", "availableQty",
                        "safetyStock", "suggestQty", "source", "status", "confirmBy", "confirmAt", "rejectReason",
                        "taskNo", "caliber");
            }
            default -> throw new BusinessException(BizCode.BIZ_FAIL, "type 必须为 health/advice");
        }
        StringBuilder csv = new StringBuilder("\uFEFF").append(String.join(",", headers)).append("\r\n");
        for (Map<String, Object> r : data) {
            List<String> cells = new ArrayList<>();
            for (String f : fields) cells.add(csvCell(r.get(f)));
            csv.append(String.join(",", cells)).append("\r\n");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("fileName", "v71-inventory-" + type + "-" + LocalDate.now().format(DATE_FMT) + ".csv");
        out.put("contentType", "text/csv;charset=UTF-8");
        out.put("charset", "UTF-8 BOM");
        out.put("readOnly", true);
        out.put("headers", headers);
        out.put("rowCount", data.size());
        out.put("csv", csv.toString());
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== 内部：健康度计算（只读库存口径） ====================

    /** 按 仓库×SKU 计算健康度指标与评分（主仓库存 + 近 N 天出库 + V6.1 未闭环差异）。 */
    private List<Map<String, Object>> computeHealth(String date, int windowDays, Long warehouseId, Long skuId) {
        StringBuilder invSql = new StringBuilder("""
                SELECT warehouse_id, owner_id, sku_id, SUM(qty_on_hand) AS on_hand,
                       SUM(qty_allocated) AS allocated, SUM(qty_locked) AS locked,
                       DATEDIFF(?, MIN(COALESCE(production_date, DATE(create_time)))) AS slow_moving_days,
                       SUM(CASE WHEN expiry_date IS NOT NULL AND expiry_date <= DATE_ADD(?, INTERVAL ? DAY)
                                THEN qty_on_hand ELSE 0 END) AS near_expiry_qty
                FROM wms_inventory.wms_inventory
                WHERE deleted = 0
                """);
        List<Object> invArgs = new ArrayList<>();
        invArgs.add(date);
        invArgs.add(date);
        invArgs.add(EXPIRY_SOON_DAYS);
        if (warehouseId != null) { invSql.append(" AND warehouse_id = ? "); invArgs.add(warehouseId); }
        if (skuId != null) { invSql.append(" AND sku_id = ? "); invArgs.add(skuId); }
        appendOwnerScope(invSql, "owner_id", false);
        appendWarehouseScope(invSql, "warehouse_id", false);
        invSql.append(" GROUP BY warehouse_id, owner_id, sku_id ORDER BY warehouse_id, owner_id, sku_id");
        List<Map<String, Object>> inv = jdbcTemplate.queryForList(invSql.toString(), invArgs.toArray());

        StringBuilder outSql = new StringBuilder("""
                SELECT warehouse_id, sku_id, SUM(CASE WHEN qty_change < 0 THEN -qty_change ELSE 0 END) AS out_qty
                FROM wms_inventory.wms_inventory_txn
                WHERE deleted = 0 AND qty_change < 0 AND txn_type IN (""" + TXN_OUT + """
                ) AND create_time >= DATE_SUB(?, INTERVAL ? DAY)
                """);
        List<Object> outArgs = new ArrayList<>();
        outArgs.add(date);
        outArgs.add(windowDays);
        if (warehouseId != null) { outSql.append(" AND warehouse_id = ? "); outArgs.add(warehouseId); }
        if (skuId != null) { outSql.append(" AND sku_id = ? "); outArgs.add(skuId); }
        appendOwnerScope(outSql, "owner_id", false);
        appendWarehouseScope(outSql, "warehouse_id", false);
        outSql.append(" GROUP BY warehouse_id, sku_id");
        Map<String, BigDecimal> outMap = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(outSql.toString(), outArgs.toArray())) {
            outMap.put(dimKey(r.get("warehouse_id"), r.get("sku_id")), numOf(r.get("out_qty")));
        }

        StringBuilder diffSql = new StringBuilder("""
                SELECT warehouse_id, sku_id, SUM(ABS(avail_diff)) AS diff_qty
                FROM wms_reconcile_diff
                WHERE deleted = 0 AND status <> 'CLOSED'
                """);
        List<Object> diffArgs = new ArrayList<>();
        if (warehouseId != null) { diffSql.append(" AND warehouse_id = ? "); diffArgs.add(warehouseId); }
        if (skuId != null) { diffSql.append(" AND sku_id = ? "); diffArgs.add(skuId); }
        appendOwnerScope(diffSql, "owner_id", false);
        appendWarehouseScope(diffSql, "warehouse_id", false);
        diffSql.append(" GROUP BY warehouse_id, sku_id");
        Map<String, BigDecimal> diffMap = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(diffSql.toString(), diffArgs.toArray())) {
            diffMap.put(dimKey(r.get("warehouse_id"), r.get("sku_id")), numOf(r.get("diff_qty")));
        }

        // 仓库×SKU 聚合（同仓跨货主合并，主导货主取可用量最大者）
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (Map<String, Object> r : inv) {
            String key = dimKey(r.get("warehouse_id"), r.get("sku_id"));
            BigDecimal onHand = numOf(r.get("on_hand"));
            BigDecimal allocated = numOf(r.get("allocated"));
            BigDecimal locked = numOf(r.get("locked"));
            BigDecimal available = onHand.subtract(allocated).subtract(locked);
            BigDecimal nearExpiry = numOf(r.get("near_expiry_qty"));
            int slowDays = intOf(r.get("slow_moving_days"), 0);
            Map<String, Object> m = merged.computeIfAbsent(key, k -> {
                Map<String, Object> init = new LinkedHashMap<>();
                init.put("warehouseId", String.valueOf(r.get("warehouse_id")));
                init.put("skuId", String.valueOf(r.get("sku_id")));
                init.put("ownerId", String.valueOf(r.get("owner_id")));
                init.put("dominantAvailable", BigDecimal.ZERO);
                init.put("onHand", BigDecimal.ZERO);
                init.put("available", BigDecimal.ZERO);
                init.put("nearExpiryQty", BigDecimal.ZERO);
                init.put("slowMovingDays", 0);
                return init;
            });
            m.put("onHand", nz(m.get("onHand")).add(onHand));
            m.put("available", nz(m.get("available")).add(available));
            m.put("nearExpiryQty", nz(m.get("nearExpiryQty")).add(nearExpiry));
            m.put("slowMovingDays", Math.max(intOf(m.get("slowMovingDays"), 0), slowDays));
            if (available.compareTo(nz(m.get("dominantAvailable"))) > 0) {
                m.put("dominantAvailable", available);
                m.put("ownerId", String.valueOf(r.get("owner_id")));
            }
        }

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> m : merged.values()) {
            String key = dimKey(m.get("warehouseId"), m.get("skuId"));
            BigDecimal onHand = nz(m.get("onHand"));
            BigDecimal available = nz(m.get("available"));
            BigDecimal nearExpiry = nz(m.get("nearExpiryQty"));
            int slowDays = intOf(m.get("slowMovingDays"), 0);
            BigDecimal outQty = outMap.getOrDefault(key, BigDecimal.ZERO);
            BigDecimal avgDailyOut = outQty.divide(BigDecimal.valueOf(windowDays), 3, RoundingMode.HALF_UP);
            BigDecimal nearExpiryRatio = onHand.signum() <= 0 ? BigDecimal.ZERO
                    : nearExpiry.multiply(BigDecimal.valueOf(100))
                    .divide(onHand, 2, RoundingMode.HALF_UP);
            BigDecimal turnoverDays = avgDailyOut.signum() <= 0 ? DAYS_NO_MOVEMENT
                    : available.divide(avgDailyOut, 2, RoundingMode.HALF_UP);
            BigDecimal reconcileDiff = diffMap.getOrDefault(key, BigDecimal.ZERO);

            int slowPenalty = slowDays >= 90 ? 25 : slowDays >= 60 ? 15 : slowDays >= 30 ? 8 : 0;
            double expiryPct = nearExpiryRatio.doubleValue();
            int expiryPenalty = expiryPct >= 20 ? 25 : expiryPct >= 10 ? 15 : expiryPct >= 5 ? 8 : 0;
            int turnoverPenalty;
            if (avgDailyOut.signum() <= 0) turnoverPenalty = 20;
            else {
                double td = turnoverDays.doubleValue();
                turnoverPenalty = td >= 120 ? 25 : td >= 60 ? 15 : td >= 30 ? 8 : 0;
            }
            BigDecimal base = onHand.compareTo(BigDecimal.ONE) < 0 ? BigDecimal.ONE : onHand;
            BigDecimal diffRatio = reconcileDiff.divide(base, 4, RoundingMode.HALF_UP);
            double diffPct = diffRatio.doubleValue() * 100;
            int diffPenalty = diffPct >= 5 ? 25 : diffPct >= 1 ? 15 : reconcileDiff.signum() > 0 ? 8 : 0;
            int score = Math.max(0, 100 - slowPenalty - expiryPenalty - turnoverPenalty - diffPenalty);
            String grade = score >= 80 ? "HEALTHY" : score >= 60 ? "WATCH" : "RISK";

            Map<String, Object> penalties = new LinkedHashMap<>();
            penalties.put("slowMoving", slowPenalty);
            penalties.put("nearExpiry", expiryPenalty);
            penalties.put("turnover", turnoverPenalty);
            penalties.put("reconcile", diffPenalty);
            penalties.put("reconcileDiffRatio", plain(diffRatio.multiply(BigDecimal.valueOf(100))));

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("warehouseId", m.get("warehouseId"));
            row.put("ownerId", m.get("ownerId"));
            row.put("skuId", m.get("skuId"));
            row.put("onHand", onHand);
            row.put("available", available);
            row.put("outQty", outQty);
            row.put("avgDailyOut", avgDailyOut);
            row.put("slowMovingDays", slowDays);
            row.put("nearExpiryRatio", nearExpiryRatio);
            row.put("turnoverDays", turnoverDays);
            row.put("reconcileDiff", reconcileDiff);
            row.put("score", score);
            row.put("grade", grade);
            row.put("gradeLabel", GRADES.get(grade).get("label"));
            row.put("penalty", penalties);
            out.add(row);
        }
        return out;
    }

    private static Map<String, Object> healthView(Map<String, Object> r) {
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("warehouseId", r.get("warehouseId"));
        v.put("ownerId", r.get("ownerId"));
        v.put("skuId", r.get("skuId"));
        v.put("onHand", plain(nz(r.get("onHand"))));
        v.put("available", plain(nz(r.get("available"))));
        v.put("outQty", plain(nz(r.get("outQty"))));
        v.put("avgDailyOut", plain(nz(r.get("avgDailyOut"))));
        v.put("slowMovingDays", r.get("slowMovingDays"));
        v.put("nearExpiryRatio", plain(nz(r.get("nearExpiryRatio"))));
        v.put("turnoverDays", plain(nz(r.get("turnoverDays"))));
        v.put("reconcileDiff", plain(nz(r.get("reconcileDiff"))));
        v.put("score", r.get("score"));
        v.put("grade", r.get("grade"));
        v.put("gradeLabel", r.get("gradeLabel"));
        v.put("penalty", r.get("penalty"));
        return v;
    }

    private static Map<String, Object> gradeSummary(List<Map<String, Object>> rows) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String grade : List.of("HEALTHY", "WATCH", "RISK")) {
            out.put(grade, rows.stream().filter(r -> grade.equals(r.get("grade"))).count());
        }
        out.put("total", (long) rows.size());
        return out;
    }

    // ==================== 内部：建议读取、状态机与范围守卫 ====================

    private Long requireAdviceId(Map<String, Object> body) {
        Long id = lng(body, "adviceId");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "adviceId 必填");
        return id;
    }

    private Map<String, Object> requireAdvice(Long adviceId, boolean write) {
        Map<String, Object> a = one("SELECT * FROM wms_replenish_advice WHERE id = ? AND deleted = 0", adviceId);
        if (a == null) throw new BusinessException(BizCode.NOT_FOUND, "补货建议不存在：" + adviceId);
        assertScope(toLong(a.get("warehouseId")), toLong(a.get("ownerId")), write);
        return a;
    }

    /** 建议状态机：仅 NEW → CONFIRMED / NEW → REJECTED 合法，其余一律拒绝。 */
    private void assertTransition(String current, String target) {
        if (!StringUtils.hasText(current) || !StringUtils.hasText(target)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "当前状态与目标状态均必填");
        }
        if ("NEW".equals(current) && ("CONFIRMED".equals(target) || "REJECTED".equals(target))) return;
        String allowed = ADVICE_TRANSITIONS.get(current);
        String hint = allowed == null ? "该状态不可再跃迁" : "仅允许 " + current + " → " + allowed;
        throw new BusinessException(BizCode.FIELD_READONLY,
                "非法状态跃迁：" + current + " → " + target + "（" + hint + "）");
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

    private static void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        if (!StringUtils.hasText(v)) return;
        where.append(" AND ").append(col);
        if (like) { where.append(" LIKE ? "); args.add("%" + v.trim() + "%"); }
        else { where.append(" = ? "); args.add(v.trim()); }
    }

    // ==================== 内部：参数解析与通用工具 ====================

    private String requireDate(Map<String, Object> body) {
        String d = dateOf(body, "snapshotDate");
        if (!StringUtils.hasText(d)) return LocalDate.now().format(DATE_FMT);
        try { return LocalDate.parse(d, DATE_FMT).format(DATE_FMT); }
        catch (DateTimeParseException e) { throw new BusinessException(BizCode.BIZ_FAIL, "日期格式必须为 yyyy-MM-dd"); }
    }

    private static String dateOf(Map<String, Object> body, String key) {
        String v = str(body, key);
        if (!StringUtils.hasText(v) && "snapshotDate".equals(key)) v = str(body, "date");
        if (!StringUtils.hasText(v) && "snapshotDate".equals(key)) v = str(body, "statDate");
        if (!StringUtils.hasText(v) && "adviceDate".equals(key)) v = str(body, "snapshotDate");
        return v;
    }

    private static int windowDays(Map<String, Object> body) {
        return intParam(body, "windowDays", 30, 1, 365);
    }

    private static int intParam(Map<String, Object> body, String key, int fallback, int min, int max) {
        Object v = body == null ? null : body.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return fallback;
        int n = intOf(v, fallback);
        return Math.min(max, Math.max(min, n));
    }

    /** 幂等先于业务校验：先 beginOrReplay 判回放，再落库；失败清占位再抛，重放带 replayed=true。 */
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

    private static String truncate(String s, int max) {
        if (s == null) return null;
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    private static String operator() {
        String u = com.wms_warehouse.common.context.UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String dimKey(Object warehouseId, Object skuId) {
        return warehouseId + "#" + skuId;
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

    private static BigDecimal numOf(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        if (v instanceof Number n) return BigDecimal.valueOf(n.doubleValue());
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static BigDecimal nz(Object v) {
        return numOf(v);
    }

    private static BigDecimal scale2(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP);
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
                else if (val instanceof java.sql.Date d) val = d.toLocalDate().format(DATE_FMT);
                else if (val instanceof java.sql.Timestamp ts) val = ts.toLocalDateTime().withNano(0).toString().replace('T', ' ');
                else if (val instanceof LocalDate ld) val = ld.format(DATE_FMT);
                else if (val instanceof LocalDateTime ldt) val = ldt.withNano(0).toString().replace('T', ' ');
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
