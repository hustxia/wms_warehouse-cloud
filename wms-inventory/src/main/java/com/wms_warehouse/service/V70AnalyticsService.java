package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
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
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V7.0 经营分析与开放平台治理：统一指标字典与快照、多维看板、报表订阅、密钥轮换、限流策略、SLA 与应用健康分。
 *
 * <p>数据源约定：本服务**不加 @DS、不加 @Transactional**（默认主库 wms_warehouse，外层事务钉住主库连接）；
 * 指标计算只读 {@code wms_inventory.wms_inventory} 与 {@code wms_inventory.wms_inventory_txn}，
 * **不与单据表分裂、本版不写库存数量、禁止直接 UPDATE qty_***。
 * 只追加表 {@code wms_open_key_history} 无 deleted 列，查询不拼 deleted = 0。
 */
@Service
public class V70AnalyticsService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final String TXN_IN = "'PUTAWAY','RECEIVE','INBOUND','RETURN_IN','INBOUND_INCREASE'";
    private static final String TXN_OUT = "'PICK','SHIP','OUTBOUND','SCRAP_OUT','EXCHANGE_OUT','OUTBOUND_PICK'";
    private static final String TXN_PICK = "'PICK','OUTBOUND_PICK'";
    private static final BigDecimal STORAGE_UNIT_PRICE = new BigDecimal("0.10");
    private static final int SLOW_MOVING_DAYS = 90;

    /** 7 项统一指标字典：口径只取自 wms_inventory_txn 与在库快照，是快照/看板/导出的唯一真源。 */
    private static final Map<String, Map<String, Object>> METRICS = Map.ofEntries(
            Map.entry("THROUGHPUT", Map.of(
                    "metricCode", "THROUGHPUT", "metricName", "吞吐件数", "group", "作业吞吐",
                    "unit", "件", "aggregation", "SUM",
                    "sourceFormula", "SUM(入库正向 qty_change) + SUM(出库负向 -qty_change)，仅 wms_inventory.wms_inventory_txn",
                    "description", "当日出入库吞吐合计，按库存流水统一口径，不与出入库单据表分裂")),
            Map.entry("INVENTORY_AGE", Map.of(
                    "metricCode", "INVENTORY_AGE", "metricName", "平均库龄", "group", "库存健康",
                    "unit", "天", "aggregation", "AVG",
                    "sourceFormula", "AVG(DATEDIFF(stat_date, COALESCE(production_date, DATE(create_time))))，仅 wms_inventory.wms_inventory 在库快照",
                    "description", "在库批次平均库龄，无生产日期回退库存创建日")),
            Map.entry("TURNOVER_RATE", Map.of(
                    "metricCode", "TURNOVER_RATE", "metricName", "库存周转率", "group", "库存健康",
                    "unit", "次", "aggregation", "AVG",
                    "sourceFormula", "当日出库流水 -SUM(qty_change<0) / 在库快照 SUM(qty_on_hand)，仅 wms_inventory.wms_inventory_txn 与 wms_inventory.wms_inventory",
                    "description", "当日出库量相对在库量的周转次数；在库量为 0 记 0")),
            Map.entry("SLOW_MOVING", Map.of(
                    "metricCode", "SLOW_MOVING", "metricName", "呆滞料数量", "group", "库存健康",
                    "unit", "件", "aggregation", "SUM",
                    "sourceFormula", "SUM(qty_on_hand) WHERE DATEDIFF(stat_date, COALESCE(production_date, DATE(create_time))) >= 90，仅 wms_inventory.wms_inventory 在库快照",
                    "description", "库龄达到 90 天及以上的在库数量")),
            Map.entry("LABOR_EFFICIENCY", Map.of(
                    "metricCode", "LABOR_EFFICIENCY", "metricName", "人效", "group", "作业效率",
                    "unit", "件/人·日", "aggregation", "AVG",
                    "sourceFormula", "当日吞吐件数 / COUNT(DISTINCT operator_id)，仅 wms_inventory.wms_inventory_txn",
                    "description", "按当日流水操作人去重计人数；无流水记 0")),
            Map.entry("PICK_EFFICIENCY", Map.of(
                    "metricCode", "PICK_EFFICIENCY", "metricName", "拣货效率", "group", "作业效率",
                    "unit", "件/单", "aggregation", "AVG",
                    "sourceFormula", "拣货流水 -SUM(qty_change<0) / 拣货流水笔数，仅 wms_inventory.wms_inventory_txn",
                    "description", "每笔拣货流水平均拣出件数；无拣货流水记 0")),
            Map.entry("OWNER_BILLING_SUMMARY", Map.of(
                    "metricCode", "OWNER_BILLING_SUMMARY", "metricName", "货主账单汇总", "group", "货主结算",
                    "unit", "元", "aggregation", "SUM",
                    "sourceFormula", "在库快照 SUM(qty_on_hand) × 0.10 元/件·天 日仓储费口径，仅 wms_inventory.wms_inventory 在库快照",
                    "description", "按在库快照估算日仓储费，统一库存口径，不引用单据表")));

    private static final Map<String, String> REPORT_NAMES = Map.ofEntries(
            Map.entry("DASHBOARD", "多维经营看板"),
            Map.entry("INVENTORY_AGE", "库龄分析报表"),
            Map.entry("TURNOVER_RATE", "周转率报表"),
            Map.entry("SLOW_MOVING", "呆滞料报表"),
            Map.entry("THROUGHPUT", "吞吐日报"),
            Map.entry("PICK_EFFICIENCY", "拣货效率报表"),
            Map.entry("OWNER_BILLING", "货主账单报表"),
            Map.entry("SLA_REPORT", "开放API SLA 报表"));

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== F-01 元数据与枚举唯一真源 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("metricCodes", METRICS.keySet().stream().sorted().collect(Collectors.toList()));
        enums.put("metricDict", new ArrayList<>(METRICS.values()));
        enums.put("reportCodes", new ArrayList<>(REPORT_NAMES.keySet()));
        enums.put("scopes", List.of("WAREHOUSE", "OWNER", "ALL"));
        enums.put("granularities", List.of("DAILY", "WEEKLY", "MONTHLY"));
        enums.put("formats", List.of("CSV"));
        enums.put("subscriptionStatus", Map.of(
                "ENABLED", "已启用", "RUNNING", "生成中", "DONE", "已生成", "PAUSED", "已暂停"));
        enums.put("exportTypes", Map.of(
                "snapshot", "指标快照", "subscription", "订阅任务", "rate", "限流策略",
                "sla", "SLA统计", "keyHistory", "密钥轮换历史"));
        enums.put("appStatus", Map.of("1", "启用", "0", "停用"));
        enums.put("healthLevels", Map.of(
                "EXCELLENT", "优秀", "GOOD", "良好", "WATCH", "需关注", "RISK", "风险"));
        out.put("enums", enums);
        out.put("metricDict", new ArrayList<>(METRICS.values()));
        out.put("caliberNote", "7 项指标统一取自 wms_inventory.wms_inventory_txn 与 wms_inventory.wms_inventory 在库快照；本版不写库存数量");

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        out.put("warehouses", warehouses);
        out.put("apps", scopedApps());
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("ownerScope", allowedOwners == null ? "ALL" : allowedOwners.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        out.put("version", "V7.0");
        return out;
    }

    /** F-02 统一指标字典查询（口径唯一真源）。 */
    public Map<String, Object> metricDict(Map<String, Object> body) {
        String code = str(body, "metricCode");
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        List<Map<String, Object>> list = METRICS.values().stream()
                .filter(m -> !StringUtils.hasText(code) || code.equals(m.get("metricCode")))
                .map(m -> new LinkedHashMap<>(m))
                .collect(Collectors.toList());
        list.sort(Comparator.comparing(m -> String.valueOf(m.get("metricCode"))));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", list.size());
        out.put("dict", list);
        out.put("sourceTables", List.of("wms_inventory.wms_inventory_txn", "wms_inventory.wms_inventory"));
        out.put("caliberNote", "指标口径统一只读库存流水与在库快照，不与单据表分裂；本版不写库存数量");
        return out;
    }

    // ==================== F-03 指标快照生成与查询 ====================

    /** 幂等重算：同 (stat_date, warehouse_id, owner_id, metric_code) 覆盖计算值，requestId 回放带 replayed。 */
    public Map<String, Object> snapshotGenerate(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_SNAPSHOT_GENERATE", () -> {
            String statDate = requireDate(body);
            Long wh = lng(body, "warehouseId");
            Long ow = lng(body, "ownerId");
            assertWriteScope(wh, ow);
            List<String> codes = metricCodes(body);
            long whKey = wh == null ? 0L : wh;
            long owKey = ow == null ? 0L : ow;
            List<Map<String, Object>> generated = new ArrayList<>();
            for (String code : codes) {
                Map<String, Object> def = METRICS.get(code);
                BigDecimal value = computeMetric(code, statDate, whKey, owKey);
                long id = IdWorker.getId();
                int n = update("""
                        INSERT INTO wms_metric_snapshot
                          (id, stat_date, warehouse_id, owner_id, metric_code, metric_value, unit,
                           source_formula, generated_at, request_id, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, ?, ?)
                        ON DUPLICATE KEY UPDATE
                          metric_value = VALUES(metric_value), unit = VALUES(unit),
                          source_formula = VALUES(source_formula), generated_at = NOW(),
                          request_id = VALUES(request_id), update_by = VALUES(update_by), update_time = NOW()
                        """, id, statDate, whKey, owKey, code, value, def.get("unit"), def.get("sourceFormula"),
                        trimToNull(str(body, "requestId")), operator(), operator());
                // MySQL INSERT ... ON DUPLICATE KEY UPDATE：插入=1，更新=2，值未变=0
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("statDate", statDate);
                r.put("warehouseId", String.valueOf(whKey));
                r.put("ownerId", String.valueOf(owKey));
                r.put("metricCode", code);
                r.put("metricValue", plain(value));
                r.put("unit", String.valueOf(def.get("unit")));
                r.put("sourceFormula", String.valueOf(def.get("sourceFormula")));
                r.put("recomputed", n == 2);
                generated.add(r);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("statDate", statDate);
            out.put("warehouseId", String.valueOf(whKey));
            out.put("ownerId", String.valueOf(owKey));
            out.put("generatedCount", generated.size());
            out.put("rows", generated);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    public Map<String, Object> snapshotPage(Map<String, Object> body) {
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "stat_date", str(body, "statDate"), false);
        appendText(where, args, "stat_date >= ?", str(body, "statDateFrom"), false, args, where);
        appendText(where, args, "stat_date <= ?", str(body, "statDateTo"), false, args, where);
        appendExact(where, args, "warehouse_id", lng(body, "warehouseId"));
        appendExact(where, args, "owner_id", lng(body, "ownerId"));
        appendText(where, args, "metric_code", str(body, "metricCode"), false);
        appendWarehouseScopeExact(where, args, "warehouse_id");
        appendOwnerScopeExact(where, args, "owner_id");
        return pageQuery("SELECT * FROM wms_metric_snapshot " + where + " ORDER BY stat_date DESC, warehouse_id, owner_id, metric_code",
                "SELECT COUNT(*) FROM wms_metric_snapshot " + where, args, body);
    }

    // ==================== F-04 多维经营看板（与快照同口径汇总） ====================

    public Map<String, Object> dashboard(Map<String, Object> body) {
        String statDate = str(body, "statDate");
        Long wh = lng(body, "warehouseId");
        Long ow = lng(body, "ownerId");
        assertQueryScope(wh, ow);
        if (!StringUtils.hasText(statDate)) {
            String maxDate = jdbcTemplate.queryForObject(
                    "SELECT DATE_FORMAT(MAX(stat_date), '%Y-%m-%d') FROM wms_metric_snapshot WHERE deleted = 0",
                    String.class);
            statDate = StringUtils.hasText(maxDate) ? maxDate : LocalDate.now().format(DATE_FMT);
        }
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND stat_date = ? ");
        List<Object> args = new ArrayList<>();
        args.add(statDate);
        appendExact(where, args, "warehouse_id", wh);
        appendExact(where, args, "owner_id", ow);
        appendWarehouseScopeExact(where, args, "warehouse_id");
        appendOwnerScopeExact(where, args, "owner_id");
        List<Map<String, Object>> snaps = rows("SELECT * FROM wms_metric_snapshot " + where + " ORDER BY metric_code, warehouse_id, owner_id", args.toArray());

        Map<String, List<BigDecimal>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> s : snaps) {
            grouped.computeIfAbsent(String.valueOf(s.get("metricCode")), k -> new ArrayList<>())
                    .add(nz(s.get("metricValue")));
        }
        List<Map<String, Object>> summary = new ArrayList<>();
        for (String code : METRICS.keySet().stream().sorted().collect(Collectors.toList())) {
            List<BigDecimal> vals = grouped.getOrDefault(code, List.of());
            Map<String, Object> def = METRICS.get(code);
            boolean sum = "SUM".equals(def.get("aggregation"));
            BigDecimal v = vals.stream().reduce(sum ? BigDecimal.ZERO : null,
                    sum ? BigDecimal::add : (a, b) -> a == null ? b : a.add(b));
            if (v == null) v = BigDecimal.ZERO;
            if (!sum && !vals.isEmpty()) v = v.divide(BigDecimal.valueOf(vals.size()), 2, RoundingMode.HALF_UP);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("metricCode", code);
            item.put("metricName", def.get("metricName"));
            item.put("unit", def.get("unit"));
            item.put("aggregation", def.get("aggregation"));
            item.put("value", plain(v.setScale(2, RoundingMode.HALF_UP)));
            item.put("sourceFormula", def.get("sourceFormula"));
            item.put("sampleCount", vals.size());
            summary.add(item);
        }
        List<Map<String, Object>> byWarehouse = dimensionGroup(snaps, "warehouseId", "全部仓库");
        List<Map<String, Object>> byOwner = dimensionGroup(snaps, "ownerId", "全部货主");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("statDate", statDate);
        out.put("caliber", "与 wms_metric_snapshot 同口径汇总（只读 wms_inventory_txn 与在库快照）；加总指标 SUM、比率/均值指标 AVG");
        out.put("snapshotCount", snaps.size());
        out.put("metricSummary", summary);
        out.put("byWarehouse", byWarehouse);
        out.put("byOwner", byOwner);
        out.put("trend", trend(statDate, wh, ow));
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== F-05 / F-10 报表订阅与导出任务 ====================

    public Map<String, Object> subscriptionPage(Map<String, Object> body) {
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "report_code", str(body, "reportCode"), false);
        appendText(where, args, "scope", str(body, "scope"), false);
        appendText(where, args, "granularity", str(body, "granularity"), false);
        appendText(where, args, "status", str(body, "status"), false);
        appendText(where, args, "receiver", str(body, "receiver"), true);
        appendText(where, args, "request_id", str(body, "requestId"), false);
        appendExact(where, args, "warehouse_id", lng(body, "warehouseId"));
        appendExact(where, args, "owner_id", lng(body, "ownerId"));
        appendZeroScope(where, args, "warehouse_id");
        appendZeroScope(where, args, "owner_id");
        return pageQuery("SELECT * FROM wms_analytics_subscription " + where + " ORDER BY id DESC",
                "SELECT COUNT(*) FROM wms_analytics_subscription " + where, args, body);
    }

    public Map<String, Object> subscriptionSave(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_SUBSCRIPTION_SAVE", () -> {
            String reportCode = str(body, "reportCode");
            String scope = str(body, "scope");
            String granularity = str(body, "granularity") == null ? "DAILY" : str(body, "granularity");
            String receiver = str(body, "receiver");
            String format = str(body, "format") == null ? "CSV" : str(body, "format");
            Long wh = lng(body, "warehouseId");
            Long ow = lng(body, "ownerId");
            if (!REPORT_NAMES.containsKey(reportCode)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reportCode 必须为 " + REPORT_NAMES.keySet());
            }
            if (!List.of("WAREHOUSE", "OWNER", "ALL").contains(scope)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "scope 必须为 WAREHOUSE/OWNER/ALL");
            }
            if (!List.of("DAILY", "WEEKLY", "MONTHLY").contains(granularity)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "granularity 必须为 DAILY/WEEKLY/MONTHLY");
            }
            if (!StringUtils.hasText(receiver) || !"CSV".equals(format)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "receiver 与 format(CSV) 必填");
            }
            assertWriteScope(wh, ow);
            Long id = lng(body, "id");
            String taskNo;
            if (id != null) {
                Map<String, Object> old = one("SELECT * FROM wms_analytics_subscription WHERE id = ? AND deleted = 0", id);
                if (old == null) throw new BusinessException(BizCode.FIELD_READONLY, "订阅任务不存在");
                assertWriteScope(toLong(old.get("warehouseId")), toLong(old.get("ownerId")));
                int n = update("""
                        UPDATE wms_analytics_subscription
                        SET report_code = ?, scope = ?, granularity = ?, receiver = ?, format = ?,
                            warehouse_id = ?, owner_id = ?, remark = ?, update_by = ?, update_time = NOW()
                        WHERE id = ? AND deleted = 0 AND status IN ('ENABLED','PAUSED')
                        """, reportCode, scope, granularity, receiver, format, wh, ow, str(body, "remark"), operator(), id);
                if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅 ENABLED/PAUSED 状态允许编辑订阅任务");
                taskNo = str(old, "taskNo");
            } else {
                taskNo = nextNo("V70-SUB");
                id = IdWorker.getId();
                update("""
                        INSERT INTO wms_analytics_subscription
                          (id, task_no, report_code, scope, granularity, receiver, format,
                           warehouse_id, owner_id, status, request_id, remark, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ENABLED', ?, ?, ?, ?)
                        """, id, taskNo, reportCode, scope, granularity, receiver, format, wh, ow,
                        trimToNull(str(body, "requestId")), str(body, "remark"), operator(), operator());
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("taskNo", taskNo);
            r.put("reportCode", reportCode);
            r.put("reportName", REPORT_NAMES.get(reportCode));
            r.put("scope", scope);
            r.put("granularity", granularity);
            r.put("receiver", receiver);
            r.put("format", format);
            r.put("status", "ENABLED");
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    /** F-05 模拟异步生成 + F-10 条件 UPDATE 状态机 ENABLED→RUNNING→DONE。 */
    public Map<String, Object> subscriptionRun(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_SUBSCRIPTION_RUN", () -> {
            Long id = lng(body, "subscriptionId");
            if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "subscriptionId 必填");
            Map<String, Object> sub = one("SELECT * FROM wms_analytics_subscription WHERE id = ? AND deleted = 0", id);
            if (sub == null) throw new BusinessException(BizCode.FIELD_READONLY, "订阅任务不存在");
            assertWriteScope(toLong(sub.get("warehouseId")), toLong(sub.get("ownerId")));
            int start = update("""
                    UPDATE wms_analytics_subscription SET status = 'RUNNING', update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0 AND status = 'ENABLED'
                    """, operator(), id);
            if (start != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅 ENABLED 状态允许执行订阅导出");
            int rows = lng(body, "mockRows") == null ? 7 : lng(body, "mockRows").intValue();
            if (rows < 0 || rows > 10000) throw new BusinessException(BizCode.BIZ_FAIL, "mockRows 需在 0~10000 之间");
            String summary = "模拟生成 " + rows + " 行 CSV（只读快照，不写库存）";
            int done = update("""
                    UPDATE wms_analytics_subscription
                    SET status = 'DONE', last_run_at = NOW(), result_summary = ?, request_id = ?,
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0 AND status = 'RUNNING'
                    """, summary, trimToNull(str(body, "requestId")), operator(), id);
            if (done != 1) throw new BusinessException(BizCode.FIELD_READONLY, "RUNNING→DONE 状态跃迁失败");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("taskNo", str(sub, "taskNo"));
            r.put("reportCode", str(sub, "reportCode"));
            r.put("status", "DONE");
            r.put("stateTransition", "ENABLED→RUNNING→DONE");
            r.put("generatedRows", rows);
            r.put("exportFile", str(sub, "taskNo") + ".csv");
            r.put("resultSummary", summary);
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    /** F-10 订阅状态机：ENABLED ⇄ PAUSED（条件 UPDATE 影响行数=1）。 */
    public Map<String, Object> subscriptionToggle(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_SUBSCRIPTION_TOGGLE", () -> {
            Long id = lng(body, "subscriptionId");
            String status = str(body, "status");
            if (id == null || !List.of("ENABLED", "PAUSED").contains(status)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "subscriptionId 与 status(ENABLED/PAUSED) 必填");
            }
            Map<String, Object> sub = one("SELECT * FROM wms_analytics_subscription WHERE id = ? AND deleted = 0", id);
            if (sub == null) throw new BusinessException(BizCode.FIELD_READONLY, "订阅任务不存在");
            assertWriteScope(toLong(sub.get("warehouseId")), toLong(sub.get("ownerId")));
            int n = update("""
                    UPDATE wms_analytics_subscription SET status = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0 AND status IN ('ENABLED','PAUSED') AND status <> ?
                    """, status, operator(), id, status);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "订阅状态跃迁失败（仅 ENABLED⇄PAUSED）");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("taskNo", str(sub, "taskNo"));
            r.put("previousStatus", str(sub, "status"));
            r.put("status", status);
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    // ==================== F-06 开放 API 密钥轮换（历史只追加，掩码不回显明文） ====================

    public Map<String, Object> openKeyRotate(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_OPEN_KEY_ROTATE", () -> {
            Long appId = lng(body, "appId");
            String reason = str(body, "reason");
            if (appId == null || !StringUtils.hasText(reason)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "appId 与 reason 必填");
            }
            int graceHours = lng(body, "graceHours") == null ? 24 : lng(body, "graceHours").intValue();
            if (graceHours < 1 || graceHours > 720) {
                throw new BusinessException(BizCode.BIZ_FAIL, "graceHours 需在 1~720 之间");
            }
            Map<String, Object> app = one("SELECT * FROM wms_open_app WHERE id = ? AND deleted = 0", appId);
            if (app == null) throw new BusinessException(BizCode.FIELD_READONLY, "开放应用不存在");
            assertAppWriteScope(appId);
            assertWriteScope(lng(body, "warehouseId"), lng(body, "ownerId"));
            String oldKey = str(app, "appKey");
            String newKey = StringUtils.hasText(str(body, "newKey"))
                    ? str(body, "newKey") : "ak-v70-" + UUID.randomUUID().toString().replace("-", "");
            String newSecret = "sk-v70-" + UUID.randomUUID().toString().replace("-", "");
            String oldMask = mask(oldKey);
            String newMask = mask(newKey);
            int n = update("""
                    UPDATE wms_open_app SET app_key = ?, app_secret = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0
                    """, newKey, newSecret, operator(), appId);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "应用密钥轮换失败");
            long historyId = IdWorker.getId();
            // 只追加表：无 deleted 列，不提供改删端点
            update("""
                    INSERT INTO wms_open_key_history
                      (id, app_id, app_code, old_key_mask, new_key_mask, effective_from, grace_until,
                       reason, created_by, request_id)
                    VALUES (?, ?, ?, ?, ?, NOW(), DATE_ADD(NOW(), INTERVAL ? HOUR), ?, ?, ?)
                    """, historyId, appId, str(app, "appCode"), oldMask, newMask,
                    graceHours, reason, operator(), trimToNull(str(body, "requestId")));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("historyId", String.valueOf(historyId));
            r.put("appId", String.valueOf(appId));
            r.put("appCode", str(app, "appCode"));
            r.put("oldKeyMask", oldMask);
            r.put("newKeyMask", newMask);
            r.put("graceHours", graceHours);
            r.put("effectiveFrom", LocalDateTime.now().withNano(0).toString());
            r.put("graceUntil", LocalDateTime.now().plusHours(graceHours).withNano(0).toString());
            r.put("reason", reason);
            r.put("plaintextReturned", false);
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    /** 只追加表查询：不拼 deleted = 0；按应用范围收窄。 */
    public Map<String, Object> openKeyHistory(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendExact(where, args, "app_id", lng(body, "appId"));
        appendText(where, args, "app_code", str(body, "appCode"), false);
        appendText(where, args, "reason", str(body, "reason"), true);
        appendText(where, args, "created_by", str(body, "createdBy"), false);
        appendText(where, args, "request_id", str(body, "requestId"), false);
        appendScopedAppFilter(where, "app_id");
        return pageQuery("SELECT * FROM wms_open_key_history " + where + " ORDER BY id DESC",
                "SELECT COUNT(*) FROM wms_open_key_history " + where, args, body);
    }

    // ==================== F-07 限流策略（列转行热更新，零 DDL） ====================

    public Map<String, Object> openRatePage(Map<String, Object> body) {
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendExact(where, args, "app_id", lng(body, "appId"));
        appendText(where, args, "app_code", str(body, "appCode"), false);
        appendText(where, args, "api_pattern", str(body, "apiPattern"), true);
        if (str(body, "enabled") != null) {
            where.append(" AND enabled = ? ");
            args.add(Integer.parseInt(str(body, "enabled")));
        }
        appendScopedAppFilter(where, "app_id");
        return pageQuery("SELECT * FROM wms_open_rate_policy " + where + " ORDER BY app_id, priority, id",
                "SELECT COUNT(*) FROM wms_open_rate_policy " + where, args, body);
    }

    public Map<String, Object> openRateSave(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_OPEN_RATE_SAVE", () -> {
            Long appId = lng(body, "appId");
            String apiPattern = str(body, "apiPattern") == null ? "*" : str(body, "apiPattern");
            int maxQps = lng(body, "maxQps") == null ? 60 : lng(body, "maxQps").intValue();
            int windowSec = lng(body, "windowSec") == null ? 60 : lng(body, "windowSec").intValue();
            int burst = lng(body, "burst") == null ? 10 : lng(body, "burst").intValue();
            int priority = lng(body, "priority") == null ? 100 : lng(body, "priority").intValue();
            int enabled = lng(body, "enabled") == null ? 1 : lng(body, "enabled").intValue();
            if (appId == null || maxQps < 0 || windowSec < 1 || windowSec > 3600 || burst < 0
                    || priority < 0 || priority > 999 || (enabled != 0 && enabled != 1)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "appId/maxQps(>=0)/windowSec(1~3600)/burst/enabled 校验失败");
            }
            Map<String, Object> app = one("SELECT * FROM wms_open_app WHERE id = ? AND deleted = 0", appId);
            if (app == null) throw new BusinessException(BizCode.FIELD_READONLY, "开放应用不存在");
            assertAppWriteScope(appId);
            assertWriteScope(lng(body, "warehouseId"), lng(body, "ownerId"));
            Long id = lng(body, "id");
            if (id != null) {
                int n = update("""
                        UPDATE wms_open_rate_policy
                        SET api_pattern = ?, max_qps = ?, window_sec = ?, burst = ?, enabled = ?,
                            priority = ?, remark = ?, update_by = ?, update_time = NOW()
                        WHERE id = ? AND deleted = 0 AND app_id = ?
                        """, apiPattern, maxQps, windowSec, burst, enabled, priority, str(body, "remark"),
                        operator(), id, appId);
                if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "限流策略不存在或不属于该应用");
            } else {
                int dup = count("SELECT COUNT(*) FROM wms_open_rate_policy WHERE app_id = ? AND api_pattern = ? AND deleted = 0",
                        appId, apiPattern);
                if (dup > 0) throw new BusinessException(BizCode.FIELD_READONLY, "同应用同端点限流策略已存在，请按 id 更新");
                id = IdWorker.getId();
                update("""
                        INSERT INTO wms_open_rate_policy
                          (id, app_id, app_code, api_pattern, max_qps, window_sec, burst, enabled, priority,
                           remark, request_id, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, id, appId, str(app, "appCode"), apiPattern, maxQps, windowSec, burst,
                        enabled, priority, str(body, "remark"), trimToNull(str(body, "requestId")), operator(), operator());
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("appId", String.valueOf(appId));
            r.put("appCode", str(app, "appCode"));
            r.put("apiPattern", apiPattern);
            r.put("maxQps", maxQps);
            r.put("windowSec", windowSec);
            r.put("burst", burst);
            r.put("enabled", enabled);
            r.put("priority", priority);
            r.put("zeroDdl", true);
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    public Map<String, Object> openRateToggle(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_OPEN_RATE_TOGGLE", () -> {
            Long policyId = lng(body, "policyId");
            Long enabled = lng(body, "enabled");
            if (policyId == null || enabled == null || (enabled != 0 && enabled != 1)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "policyId 与 enabled(0/1) 必填");
            }
            Map<String, Object> policy = one("SELECT * FROM wms_open_rate_policy WHERE id = ? AND deleted = 0", policyId);
            if (policy == null) throw new BusinessException(BizCode.FIELD_READONLY, "限流策略不存在");
            assertAppWriteScope(toLong(policy.get("appId")));
            int n = update("""
                    UPDATE wms_open_rate_policy SET enabled = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0 AND enabled <> ?
                    """, enabled.intValue(), operator(), policyId, enabled.intValue());
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "限流策略状态跃迁失败");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(policyId));
            r.put("appId", String.valueOf(policy.get("appId")));
            r.put("apiPattern", str(policy, "apiPattern"));
            r.put("enabled", enabled);
            r.put("zeroDdl", true);
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    public Map<String, Object> openRateEffective(Map<String, Object> body) {
        Long appId = lng(body, "appId");
        String apiPath = str(body, "apiPath");
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND enabled = 1 ");
        List<Object> args = new ArrayList<>();
        appendExact(where, args, "app_id", appId);
        appendScopedAppFilter(where, "app_id");
        List<Map<String, Object>> list = rows("SELECT * FROM wms_open_rate_policy " + where + " ORDER BY priority ASC, id ASC", args.toArray());
        Map<String, Object> matched = null;
        int best = Integer.MIN_VALUE;
        for (Map<String, Object> p : list) {
            String pattern = str(p, "apiPattern");
            if (!"*".equals(pattern) && !pattern.endsWith("*")) continue;
            boolean exact = !"*".equals(pattern);
            if (exact && (apiPath == null || !apiPath.startsWith(pattern.substring(0, pattern.length() - 1)))) continue;
            // 端点前缀匹配优先于通配；同层 priority 数值越小优先级越高
            int score = (exact ? 100000 : 0) + (999 - Math.min(999, Integer.parseInt(String.valueOf(p.get("priority")))));
            if (score > best) { best = score; matched = p; }
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("appId", appId == null ? null : String.valueOf(appId));
        r.put("apiPath", apiPath);
        if (matched == null) {
            r.put("source", "DEFAULT");
            r.put("policyId", null);
            r.put("apiPattern", "*");
            r.put("maxQps", 60);
            r.put("windowSec", 60);
            r.put("burst", 10);
            r.put("priority", 999);
        } else {
            r.put("source", "POLICY");
            r.put("policyId", String.valueOf(matched.get("id")));
            r.put("apiPattern", str(matched, "apiPattern"));
            r.put("maxQps", matched.get("maxQps"));
            r.put("windowSec", matched.get("windowSec"));
            r.put("burst", matched.get("burst"));
            r.put("priority", matched.get("priority"));
        }
        r.put("inventoryWrites", 0);
        return r;
    }

    // ==================== F-08 调用统计与 SLA 达成率 ====================

    public Map<String, Object> openSlaPage(Map<String, Object> body) {
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendExact(where, args, "app_id", lng(body, "appId"));
        appendText(where, args, "app_code", str(body, "appCode"), false);
        appendText(where, args, "stat_date", str(body, "statDate"), false);
        appendText(where, args, "stat_date >= ?", str(body, "statDateFrom"), false, args, where);
        appendText(where, args, "stat_date <= ?", str(body, "statDateTo"), false, args, where);
        appendText(where, args, "api_pattern", str(body, "apiPattern"), false);
        appendScopedAppFilter(where, "app_id");
        return pageQuery("SELECT * FROM wms_open_sla_stat " + where + " ORDER BY stat_date DESC, app_id, api_pattern",
                "SELECT COUNT(*) FROM wms_open_sla_stat " + where, args, body);
    }

    public Map<String, Object> openSlaCalc(Map<String, Object> body) {
        Long appId = lng(body, "appId");
        String statDate = str(body, "statDate");
        BigDecimal target = dec(body, "targetRate") == null ? new BigDecimal("99.00") : dec(body, "targetRate");
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendExact(where, args, "app_id", appId);
        appendText(where, args, "stat_date", statDate, false);
        appendScopedAppFilter(where, "app_id");
        List<Map<String, Object>> rows = rows("SELECT * FROM wms_open_sla_stat " + where + " ORDER BY stat_date DESC, app_id", args.toArray());
        long total = 0, success = 0, fail = 0;
        BigDecimal weightedAvg = BigDecimal.ZERO;
        BigDecimal weightedP95 = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) {
            long t = toLong(r.get("totalCalls")) == null ? 0 : toLong(r.get("totalCalls"));
            long s = toLong(r.get("successCalls")) == null ? 0 : toLong(r.get("successCalls"));
            long f = toLong(r.get("failCalls")) == null ? 0 : toLong(r.get("failCalls"));
            total += t; success += s; fail += f;
            weightedAvg = weightedAvg.add(nz(r.get("avgMs")).multiply(BigDecimal.valueOf(t)));
            weightedP95 = weightedP95.add(nz(r.get("p95Ms")).multiply(BigDecimal.valueOf(t)));
        }
        BigDecimal slaRate = total == 0 ? BigDecimal.ZERO
                : BigDecimal.valueOf(success).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        BigDecimal avgMs = total == 0 ? BigDecimal.ZERO : weightedAvg.divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        BigDecimal p95Ms = total == 0 ? BigDecimal.ZERO : weightedP95.divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("appId", appId == null ? null : String.valueOf(appId));
        out.put("statDate", statDate);
        out.put("targetRate", plain(target));
        out.put("totalCalls", total);
        out.put("successCalls", success);
        out.put("failCalls", fail);
        out.put("avgMs", plain(avgMs));
        out.put("p95Ms", plain(p95Ms));
        out.put("slaRate", plain(slaRate));
        out.put("achieved", slaRate.compareTo(target) >= 0);
        out.put("caliber", "wms_open_sla_stat 只读聚合；SLA达成率 = success_calls / total_calls × 100%");
        out.put("rows", rows);
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== F-09 开发者应用健康分与状态机 ====================

    public Map<String, Object> openAppHealth(Map<String, Object> body) {
        Long appId = lng(body, "appId");
        String statDate = str(body, "statDate");
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        List<Map<String, Object>> apps = scopedApps();
        if (appId != null) apps.removeIf(a -> !String.valueOf(appId).equals(String.valueOf(a.get("id"))));
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> app : apps) {
            String aid = String.valueOf(app.get("id"));
            Map<String, Object> sla = one("""
                    SELECT total_calls, success_calls, fail_calls, avg_ms, p95_ms, sla_rate
                    FROM wms_open_sla_stat WHERE app_id = ? AND deleted = 0
                      AND (? IS NULL OR stat_date = ?) ORDER BY stat_date DESC LIMIT 1
                    """, appIdOf(aid), statDate, statDate);
            long total = sla == null ? 0 : toLong(sla.get("totalCalls"));
            long success = sla == null ? 0 : toLong(sla.get("successCalls"));
            BigDecimal slaRate = sla == null ? BigDecimal.ZERO : nz(sla.get("slaRate"));
            int enabledPolicies = count("""
                    SELECT COUNT(*) FROM wms_open_rate_policy WHERE app_id = ? AND enabled = 1 AND deleted = 0
                    """, appIdOf(aid));
            int recentRotations = count("""
                    SELECT COUNT(*) FROM wms_open_key_history WHERE app_id = ? AND effective_from >= DATE_SUB(NOW(), INTERVAL 90 DAY)
                    """, appIdOf(aid));
            BigDecimal score = BigDecimal.ZERO;
            score = score.add(slaRate.multiply(new BigDecimal("0.50")));
            score = score.add(total == 0 ? BigDecimal.ZERO
                    : BigDecimal.valueOf(success).multiply(BigDecimal.valueOf(20)).divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP));
            score = score.add(BigDecimal.valueOf(Math.min(1, enabledPolicies) * 15));
            score = score.add(BigDecimal.valueOf(Math.min(1, recentRotations) * 15));
            score = score.setScale(2, RoundingMode.HALF_UP).min(BigDecimal.valueOf(100));
            String level = score.compareTo(new BigDecimal("85")) >= 0 ? "EXCELLENT"
                    : score.compareTo(new BigDecimal("70")) >= 0 ? "GOOD"
                    : score.compareTo(new BigDecimal("50")) >= 0 ? "WATCH" : "RISK";
            Map<String, Object> apiApp = one("SELECT status FROM wms_api_app WHERE app_code = ? AND deleted = 0", str(app, "appCode"));
            int status = apiApp != null ? Integer.parseInt(String.valueOf(apiApp.get("status")))
                    : Integer.parseInt(String.valueOf(app.get("status")));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("appId", aid);
            item.put("appCode", str(app, "appCode"));
            item.put("appName", str(app, "appName"));
            item.put("appType", str(app, "appType"));
            item.put("status", status);
            item.put("statusLabel", status == 1 ? "启用" : "停用");
            item.put("healthScore", plain(score));
            item.put("healthLevel", level);
            item.put("healthLabel", levelLabel(level));
            item.put("slaRate", plain(slaRate));
            item.put("totalCalls", total);
            item.put("enabledPolicies", enabledPolicies);
            item.put("recentRotations", recentRotations);
            item.put("avgMs", sla == null ? "0" : plain(sla.get("avgMs")));
            item.put("p95Ms", sla == null ? "0" : plain(sla.get("p95Ms")));
            result.add(item);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", result.size());
        out.put("apps", result);
        out.put("caliber", "健康分 = SLA×50% + 成功率×20 + 限流策略覆盖15 + 近90天密钥轮换15；状态机启用(1)/停用(0)集中管理");
        out.put("stateMachine", Map.of("1", "启用", "0", "停用"));
        out.put("inventoryWrites", 0);
        return out;
    }

    /** F-09 集中状态机：同步 wms_open_app 与 wms_api_app，条件 UPDATE 影响行数=1。 */
    public Map<String, Object> openAppToggle(Map<String, Object> body) {
        return write(str(body, "requestId"), "V70_OPEN_APP_TOGGLE", () -> {
            Long appId = lng(body, "appId");
            Long status = lng(body, "status");
            if (appId == null || status == null || (status != 0 && status != 1)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "appId 与 status(0/1) 必填");
            }
            Map<String, Object> app = one("SELECT * FROM wms_open_app WHERE id = ? AND deleted = 0", appId);
            if (app == null) throw new BusinessException(BizCode.FIELD_READONLY, "开放应用不存在");
            assertAppWriteScope(appId);
            assertWriteScope(lng(body, "warehouseId"), lng(body, "ownerId"));
            int previous = Integer.parseInt(String.valueOf(app.get("status")));
            int n = update("""
                    UPDATE wms_open_app SET status = ?, update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0 AND status <> ?
                    """, status.intValue(), operator(), appId, status.intValue());
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "应用状态跃迁失败（状态未变化）");
            update("""
                    UPDATE wms_api_app SET status = ?, update_by = ?, update_time = NOW()
                    WHERE app_code = ? AND deleted = 0
                    """, status.intValue(), operator(), str(app, "appCode"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("appId", String.valueOf(appId));
            r.put("appCode", str(app, "appCode"));
            r.put("previousStatus", previous);
            r.put("status", status);
            r.put("statusLabel", status == 1 ? "启用" : "停用");
            r.put("stateMachine", previous + "→" + status);
            r.put("inventoryWrites", 0);
            return r;
        });
    }

    // ==================== F-11 只读 CSV 导出 ====================

    public Map<String, Object> exportCsv(Map<String, Object> body) {
        String type = str(body, "type");
        assertQueryScope(lng(body, "warehouseId"), lng(body, "ownerId"));
        List<Map<String, Object>> rows;
        List<String> headers;
        List<String> fields;
        StringBuilder where;
        List<Object> args = new ArrayList<>();
        switch (type == null ? "" : type) {
            case "snapshot" -> {
                where = new StringBuilder(" WHERE deleted = 0 ");
                appendText(where, args, "stat_date", str(body, "statDate"), false);
                appendExact(where, args, "warehouse_id", lng(body, "warehouseId"));
                appendExact(where, args, "owner_id", lng(body, "ownerId"));
                appendWarehouseScopeExact(where, args, "warehouse_id");
                appendOwnerScopeExact(where, args, "owner_id");
                rows = rows("SELECT * FROM wms_metric_snapshot " + where + " ORDER BY stat_date DESC, id LIMIT 500", args.toArray());
                headers = List.of("统计日期", "仓库ID", "货主ID", "指标编码", "指标值", "单位", "口径公式", "生成时间");
                fields = List.of("statDate", "warehouseId", "ownerId", "metricCode", "metricValue", "unit", "sourceFormula", "generatedAt");
            }
            case "subscription" -> {
                where = new StringBuilder(" WHERE deleted = 0 ");
                appendText(where, args, "report_code", str(body, "reportCode"), false);
                appendZeroScope(where, args, "warehouse_id");
                appendZeroScope(where, args, "owner_id");
                rows = rows("SELECT * FROM wms_analytics_subscription " + where + " ORDER BY id DESC LIMIT 500", args.toArray());
                headers = List.of("任务编号", "报表编码", "范围", "粒度", "接收人", "格式", "状态", "最近运行");
                fields = List.of("taskNo", "reportCode", "scope", "granularity", "receiver", "format", "status", "lastRunAt");
            }
            case "rate" -> {
                where = new StringBuilder(" WHERE deleted = 0 ");
                appendExact(where, args, "app_id", lng(body, "appId"));
                appendScopedAppFilter(where, "app_id");
                rows = rows("SELECT * FROM wms_open_rate_policy " + where + " ORDER BY app_id, priority LIMIT 500", args.toArray());
                headers = List.of("应用ID", "应用编码", "端点模式", "最大QPS", "窗口秒", "突发", "启用", "优先级");
                fields = List.of("appId", "appCode", "apiPattern", "maxQps", "windowSec", "burst", "enabled", "priority");
            }
            case "sla" -> {
                where = new StringBuilder(" WHERE deleted = 0 ");
                appendExact(where, args, "app_id", lng(body, "appId"));
                appendText(where, args, "stat_date", str(body, "statDate"), false);
                appendScopedAppFilter(where, "app_id");
                rows = rows("SELECT * FROM wms_open_sla_stat " + where + " ORDER BY stat_date DESC, app_id LIMIT 500", args.toArray());
                headers = List.of("应用ID", "统计日期", "总调用", "成功调用", "失败调用", "平均毫秒", "P95毫秒", "SLA率%");
                fields = List.of("appId", "statDate", "totalCalls", "successCalls", "failCalls", "avgMs", "p95Ms", "slaRate");
            }
            case "keyHistory" -> {
                where = new StringBuilder(" WHERE 1 = 1 ");
                appendExact(where, args, "app_id", lng(body, "appId"));
                appendScopedAppFilter(where, "app_id");
                // 只追加表：不拼 deleted = 0
                rows = rows("SELECT * FROM wms_open_key_history " + where + " ORDER BY id DESC LIMIT 500", args.toArray());
                headers = List.of("应用ID", "应用编码", "旧密钥掩码", "新密钥掩码", "生效时间", "宽限截止", "轮换原因", "操作人");
                fields = List.of("appId", "appCode", "oldKeyMask", "newKeyMask", "effectiveFrom", "graceUntil", "reason", "createdBy");
            }
            default -> throw new BusinessException(BizCode.BIZ_FAIL,
                    "type 必须为 snapshot/subscription/rate/sla/keyHistory");
        }
        StringBuilder csv = new StringBuilder("\uFEFF").append(String.join(",", headers)).append("\n");
        for (Map<String, Object> r : rows) {
            List<String> cells = new ArrayList<>();
            for (String f : fields) cells.add(csvCell(r.get(f)));
            csv.append(String.join(",", cells)).append("\n");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", type);
        out.put("fileName", "V70-" + type + "-" + LocalDate.now().format(DATE_FMT) + ".csv");
        out.put("charset", "UTF-8 BOM");
        out.put("header", String.join(",", headers));
        out.put("rowCount", rows.size());
        out.put("content", csv.toString());
        out.put("readonly", true);
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== F-12 越权守卫核验 ====================

    public Map<String, Object> guardVerify(Map<String, Object> body) {
        String mode = str(body, "mode") == null ? "QUERY" : str(body, "mode");
        Long wh = lng(body, "warehouseId");
        Long ow = lng(body, "ownerId");
        if ("WRITE".equals(mode)) {
            assertWriteScope(wh, ow);
        } else if ("QUERY".equals(mode)) {
            assertQueryScope(wh, ow);
        } else {
            throw new BusinessException(BizCode.BIZ_FAIL, "mode 必须为 QUERY/WRITE");
        }
        Set<Long> allowedWh = warehouseScopeGuard.allowedOrNull();
        Set<Long> allowedOw = ownerScopeGuard.allowedOrNull();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", mode);
        out.put("warehouseId", wh == null ? null : String.valueOf(wh));
        out.put("ownerId", ow == null ? null : String.valueOf(ow));
        out.put("username", operator());
        out.put("warehouseScope", allowedWh == null ? "ALL" : allowedWh.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("ownerScope", allowedOw == null ? "ALL" : allowedOw.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("allowed", true);
        out.put("cleanupPrefix", "V70-%");
        out.put("inventoryWrites", 0);
        return out;
    }

    // ==================== 内部：指标计算（只读库存流水与在库快照） ====================

    private BigDecimal computeMetric(String code, String statDate, Long wh, Long ow) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        switch (code) {
            case "THROUGHPUT" -> {
                txnWhere(statDate, wh, ow, where, args);
                String sql = "SELECT COALESCE(SUM(CASE "
                        + "WHEN txn_type IN (" + TXN_IN + ") AND qty_change > 0 THEN qty_change "
                        + "WHEN txn_type IN (" + TXN_OUT + ") AND qty_change < 0 THEN -qty_change "
                        + "ELSE 0 END), 0) AS v " + where;
                Map<String, Object> r = one(sql, args.toArray());
                return r == null ? BigDecimal.ZERO : nz(r.get("v")).stripTrailingZeros();
            }
            case "INVENTORY_AGE" -> {
                invWhere(wh, ow, where, args);
                List<Object> all = new ArrayList<>();
                all.add(statDate);
                all.addAll(args);
                Map<String, Object> r = one("SELECT AVG(DATEDIFF(?, COALESCE(production_date, DATE(create_time)))) AS v "
                        + where, all.toArray());
                return r == null ? BigDecimal.ZERO : scale2(nz(r.get("v")));
            }
            case "TURNOVER_RATE" -> {
                txnWhere(statDate, wh, ow, where, args);
                String sql = "SELECT COALESCE(SUM(CASE WHEN txn_type IN (" + TXN_OUT
                        + ") AND qty_change < 0 THEN -qty_change ELSE 0 END), 0) AS v " + where;
                BigDecimal outQty = nz(one(sql, args.toArray()).get("v"));
                StringBuilder iw = new StringBuilder();
                List<Object> ia = new ArrayList<>();
                invWhere(wh, ow, iw, ia);
                BigDecimal onHand = nz(one("SELECT COALESCE(SUM(qty_on_hand), 0) AS v " + iw, ia.toArray()).get("v"));
                return onHand.signum() <= 0 ? BigDecimal.ZERO : outQty.divide(onHand, 4, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case "SLOW_MOVING" -> {
                invWhere(wh, ow, where, args);
                List<Object> all = new ArrayList<>(args);
                all.add(statDate);
                Map<String, Object> r = one("SELECT COALESCE(SUM(qty_on_hand), 0) AS v " + where
                        + " AND DATEDIFF(?, COALESCE(production_date, DATE(create_time))) >= " + SLOW_MOVING_DAYS,
                        all.toArray());
                return r == null ? BigDecimal.ZERO : nz(r.get("v")).stripTrailingZeros();
            }
            case "LABOR_EFFICIENCY" -> {
                BigDecimal throughput = computeMetric("THROUGHPUT", statDate, wh, ow);
                txnWhere(statDate, wh, ow, where, args);
                long operators = toLong(one("SELECT COUNT(DISTINCT operator_id) AS v " + where, args.toArray()).get("v"));
                return operators <= 0 ? BigDecimal.ZERO : throughput.divide(BigDecimal.valueOf(operators), 2, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case "PICK_EFFICIENCY" -> {
                txnWhere(statDate, wh, ow, where, args);
                String sql = "SELECT COALESCE(SUM(CASE WHEN txn_type IN (" + TXN_PICK
                        + ") AND qty_change < 0 THEN -qty_change ELSE 0 END), 0) AS qty, "
                        + "COALESCE(SUM(CASE WHEN txn_type IN (" + TXN_PICK
                        + ") AND qty_change < 0 THEN 1 ELSE 0 END), 0) AS cnt " + where;
                Map<String, Object> r = one(sql, args.toArray());
                long cnt = r == null ? 0 : toLong(r.get("cnt"));
                BigDecimal qty = r == null ? BigDecimal.ZERO : nz(r.get("qty"));
                return cnt <= 0 ? BigDecimal.ZERO : qty.divide(BigDecimal.valueOf(cnt), 2, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            case "OWNER_BILLING_SUMMARY" -> {
                invWhere(wh, ow, where, args);
                Map<String, Object> r = one("SELECT COALESCE(SUM(qty_on_hand), 0) AS v " + where, args.toArray());
                return (r == null ? BigDecimal.ZERO : nz(r.get("v")))
                        .multiply(STORAGE_UNIT_PRICE).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
            }
            default -> throw new BusinessException(BizCode.BIZ_FAIL, "未知指标编码：" + code);
        }
    }

    private void txnWhere(String statDate, Long wh, Long ow, StringBuilder where, List<Object> args) {
        where.append(" FROM wms_inventory.wms_inventory_txn WHERE deleted = 0 ");
        where.append(" AND created_at >= ? AND created_at < DATE_ADD(?, INTERVAL 1 DAY) ");
        args.add(statDate);
        args.add(statDate);
        appendExactFilters(where, args, wh, ow);
    }

    private void invWhere(Long wh, Long ow, StringBuilder where, List<Object> args) {
        where.append(" FROM wms_inventory.wms_inventory WHERE deleted = 0 AND qty_on_hand > 0 ");
        appendExactFilters(where, args, wh, ow);
    }

    private void appendExactFilters(StringBuilder where, List<Object> args, Long wh, Long ow) {
        if (wh != null && wh != 0) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (ow != null && ow != 0) { where.append(" AND owner_id = ? "); args.add(ow); }
        appendWarehouseScopeExact(where, args, "warehouse_id");
        appendOwnerScopeExact(where, args, "owner_id");
    }

    private List<Map<String, Object>> dimensionGroup(List<Map<String, Object>> snaps, String key, String zeroLabel) {
        Map<String, Map<String, List<BigDecimal>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> s : snaps) {
            String dim = String.valueOf(s.get(key));
            String code = String.valueOf(s.get("metricCode"));
            groups.computeIfAbsent(dim, k -> new LinkedHashMap<>())
                    .computeIfAbsent(code, k -> new ArrayList<>())
                    .add(nz(s.get("metricValue")));
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, Map<String, List<BigDecimal>>> e : groups.entrySet()) {
            Map<String, Object> dim = new LinkedHashMap<>();
            dim.put(key, e.getKey());
            dim.put("label", "0".equals(e.getKey()) ? zeroLabel : e.getKey());
            for (Map.Entry<String, List<BigDecimal>> m : e.getValue().entrySet()) {
                boolean sum = "SUM".equals(METRICS.getOrDefault(m.getKey(), Map.of("aggregation", "AVG")).get("aggregation"));
                BigDecimal v = m.getValue().stream().reduce(sum ? BigDecimal.ZERO : null,
                        sum ? BigDecimal::add : (a, b) -> a == null ? b : a.add(b));
                if (v == null) v = BigDecimal.ZERO;
                if (!sum && !m.getValue().isEmpty()) {
                    v = v.divide(BigDecimal.valueOf(m.getValue().size()), 2, RoundingMode.HALF_UP);
                }
                dim.put(m.getKey(), plain(v.setScale(2, RoundingMode.HALF_UP)));
            }
            out.add(dim);
        }
        return out;
    }

    private List<Map<String, Object>> trend(String statDate, Long wh, Long ow) {
        LocalDate end;
        try { end = LocalDate.parse(statDate); } catch (DateTimeParseException e) { end = LocalDate.now(); }
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND stat_date >= ? AND stat_date <= ? ");
        List<Object> args = new ArrayList<>();
        args.add(end.minusDays(6).format(DATE_FMT));
        args.add(end.format(DATE_FMT));
        appendExact(where, args, "warehouse_id", wh);
        appendExact(where, args, "owner_id", ow);
        appendWarehouseScopeExact(where, args, "warehouse_id");
        appendOwnerScopeExact(where, args, "owner_id");
        return rows("SELECT stat_date, metric_code, SUM(metric_value) AS metric_value FROM wms_metric_snapshot "
                + where + " GROUP BY stat_date, metric_code ORDER BY stat_date", args.toArray());
    }

    // ==================== 内部：权限范围、幂等、序列化 ====================

    private void assertQueryScope(Long warehouseId, Long ownerId) {
        if (ownerId != null && ownerId != 0) ownerScopeGuard.assertQueryAllowed(ownerId);
        if (warehouseId != null && warehouseId != 0) warehouseScopeGuard.assertQueryWarehouse(warehouseId);
    }

    private void assertWriteScope(Long warehouseId, Long ownerId) {
        if (ownerId != null && ownerId != 0) ownerScopeGuard.assertOwnerAllowed(ownerId);
        else if (ownerId != null && ownerScopeGuard.allowedOrNull() != null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "无权访问该货主资源");
        }
        if (warehouseId != null && warehouseId != 0) warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        else if (warehouseId != null && warehouseScopeGuard.allowedOrNull() != null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "无权操作该仓库数据");
        }
    }

    private void assertAppWriteScope(Long appId) {
        Map<String, Object> app = one("""
                SELECT a.warehouse_id, p.owner_id FROM wms_open_app a
                LEFT JOIN wms_api_app p ON p.app_code = a.app_code AND p.deleted = 0
                WHERE a.id = ? AND a.deleted = 0
                """, appId);
        if (app == null) throw new BusinessException(BizCode.FIELD_READONLY, "开放应用不存在");
        assertWriteScope(toLong(app.get("warehouseId")), toLong(app.get("ownerId")));
    }

    /** 按仓库/货主范围收窄可见应用集合；admin 与非受限用户返回全部应用。 */
    private List<Map<String, Object>> scopedApps() {
        List<Map<String, Object>> apps = rows("SELECT * FROM wms_open_app WHERE deleted = 0 ORDER BY id");
        Set<Long> allowedWh = warehouseScopeGuard.allowedOrNull();
        if (allowedWh != null) {
            apps.removeIf(a -> {
                Long w = toLong(a.get("warehouseId"));
                return w != null && w != 0 && !allowedWh.contains(w);
            });
        }
        Set<Long> allowedOw = ownerScopeGuard.allowedOrNull();
        if (allowedOw != null) {
            List<Map<String, Object>> bind = rows("SELECT app_code, owner_id FROM wms_api_app WHERE deleted = 0");
            Set<String> visible = new HashSet<>();
            for (Map<String, Object> b : bind) {
                Long o = toLong(b.get("ownerId"));
                if (o == null || o == 0 || allowedOw.contains(o)) visible.add(String.valueOf(b.get("appCode")));
            }
            apps.removeIf(a -> !visible.contains(String.valueOf(a.get("appCode"))));
        }
        return apps;
    }

    private void appendScopedAppFilter(StringBuilder where, String col) {
        List<Map<String, Object>> apps = scopedApps();
        if (apps.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        String ids = apps.stream().map(a -> String.valueOf(a.get("id"))).collect(Collectors.joining(","));
        where.append(" AND ").append(col).append(" IN (").append(ids).append(") ");
    }

    private void appendWarehouseScopeExact(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    private void appendOwnerScopeExact(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    /** 可空维度列的可见范围（NULL / 0 = 不限；受限用户须落在授权集合内）。 */
    private void appendZeroScope(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = "warehouse_id".equals(col)
                ? warehouseScopeGuard.allowedOrNull() : ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        where.append(" AND (").append(col).append(" IS NULL OR ").append(col).append(" = 0 OR ")
                .append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
    }

    /** 幂等先于业务校验：先判回放，再做状态/范围校验；失败手工删占位再抛；重放带 replayed=true。 */
    private Map<String, Object> write(String requestId, String action, Supplier<Map<String, Object>> fn) {
        if (!StringUtils.hasText(requestId)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 必填");
        }
        String reqId = requestId.trim();
        Map<String, Object> replay = idempotentService.beginOrReplay(reqId, action, "");
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>(replay);
            out.put("replayed", true);
            return out;
        }
        try {
            Map<String, Object> result = fn.get();
            idempotentService.finish(reqId, result);
            return result;
        } catch (RuntimeException e) {
            try {
                jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", reqId);
            } catch (RuntimeException ignored) {
                // 清理失败不掩盖业务异常
            }
            throw e;
        }
    }

    private Map<String, Object> pageQuery(String dataSql, String countSql, List<Object> args, Map<String, Object> body) {
        int total = count(countSql, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows(dataSql + " LIMIT ? OFFSET ?", pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    private List<String> metricCodes(Map<String, Object> body) {
        Object v = body == null ? null : body.get("metricCodes");
        if (!(v instanceof List<?> list) || list.isEmpty()) {
            return METRICS.keySet().stream().sorted().collect(Collectors.toList());
        }
        List<String> out = new ArrayList<>();
        for (Object o : list) {
            String code = String.valueOf(o).trim();
            if (!METRICS.containsKey(code)) throw new BusinessException(BizCode.BIZ_FAIL, "未知指标编码：" + code);
            if (!out.contains(code)) out.add(code);
        }
        return out;
    }

    private String requireDate(Map<String, Object> body) {
        String d = str(body, "statDate");
        if (!StringUtils.hasText(d)) throw new BusinessException(BizCode.BIZ_FAIL, "statDate 必填（yyyy-MM-dd）");
        try { return LocalDate.parse(d, DATE_FMT).format(DATE_FMT); }
        catch (DateTimeParseException e) { throw new BusinessException(BizCode.BIZ_FAIL, "statDate 格式必须为 yyyy-MM-dd"); }
    }

    private static String mask(String key) {
        if (!StringUtils.hasText(key)) return "****";
        int len = key.length();
        int edge = Math.max(2, Math.min(4, len / 4));
        return key.substring(0, edge) + "****" + key.substring(len - Math.min(edge, len - edge));
    }

    private static String levelLabel(String level) {
        return Map.of("EXCELLENT", "优秀", "GOOD", "良好", "WATCH", "需关注", "RISK", "风险")
                .getOrDefault(level, level);
    }

    private static String csvCell(Object v) {
        if (v == null) return "";
        String s = String.valueOf(v);
        if (s.contains(",") || s.contains("\"") || s.contains("\n")) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        appendText(where, args, col, v, like, args, where);
    }

    private static void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like,
                                   List<Object> ignoredArgs, StringBuilder ignoredWhere) {
        if (!StringUtils.hasText(v)) return;
        if (col.contains("?")) {
            where.append(" AND ").append(col.replace("?", "?"));
            args.add(v.trim());
            return;
        }
        where.append(" AND ").append(col);
        if (like) { where.append(" LIKE ? "); args.add("%" + v.trim() + "%"); }
        else { where.append(" = ? "); args.add(v.trim()); }
    }

    private static void appendExact(StringBuilder where, List<Object> args, String col, Long v) {
        if (v == null) return;
        where.append(" AND ").append(col).append(" = ? ");
        args.add(v);
    }

    private static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    private static String operator() {
        String u = UserContext.getUsername();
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

    private static Long appIdOf(String s) {
        return StringUtils.hasText(s) ? Long.valueOf(s) : null;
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

    private static BigDecimal nz(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static BigDecimal scale2(BigDecimal v) {
        return v.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
    }

    private static String plain(Object v) {
        if (v == null) return "0";
        BigDecimal b = v instanceof BigDecimal d ? d : new BigDecimal(String.valueOf(v));
        return b.stripTrailingZeros().toPlainString();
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
        return list.isEmpty() ? null : normalize(list.get(0));
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(sql, args)) {
            out.add(normalize(r));
        }
        return out;
    }

    private static Map<String, Object> normalize(Map<String, Object> raw) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String key = camel(e.getKey());
            Object val = e.getValue();
            if (val instanceof BigDecimal d) val = plain(d);
            else if (val != null && ("id".equals(key) || key.endsWith("Id"))) val = String.valueOf(val);
            row.put(key, val);
        }
        return row;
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
