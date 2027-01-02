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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V6.2 可观测性与运维韧性：链路跨度、慢 SQL、死信重放、告警静默与状态机、健康分、工单、看板、只读 CSV 导出。
 *
 * <p>数据源约定：本服务**不加 @DS、不加 @Transactional**——4 张新表全在主库 wms_warehouse，
 * 外层包事务钉住主库连接；本版只读或只写台账/状态，绝不 UPDATE wms_inventory.qty_*。
 * 涉及库存数量补偿的动作只登记台账与结果，由既有 InventoryCoreService / MQ 补偿链路执行。
 */
@Service
public class V62ObservabilityService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final String DICT_CODE = "wms_v62_slow_sql_threshold";
    private static final int DEFAULT_THRESHOLD_MS = 500;

    /** 告警集中状态机：动作 → 允许的原状态 */
    private static final Map<String, List<String>> ALERT_TRANSITIONS = Map.of(
            "ACK", List.of("OPEN", "ESCALATED"),
            "ESCALATE", List.of("ACK"),
            "CLOSE", List.of("ACK", "ESCALATED"));
    private static final Map<String, String> ALERT_TARGETS = Map.of(
            "ACK", "ACK", "ESCALATE", "ESCALATED", "CLOSE", "CLOSED");

    private static final List<String> CSV_KINDS = List.of(
            "TRACE", "SLOW_SQL", "DLQ", "REPLAY", "ALERT", "SILENCE", "TICKET", "TICKET_LOG");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== F-01 元数据 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("spanMethods", List.of("GET", "POST", "PUT", "DELETE", "SQL", "MQ"));
        enums.put("replayStatuses", Map.of(
                "APPLIED", "已申请", "REPLAYED", "已交补偿链路", "FAILED", "重放失败", "CANCELLED", "已撤销"));
        enums.put("alertStatuses", Map.of(
                "OPEN", "待确认", "ACK", "已确认", "ESCALATED", "已升级", "CLOSED", "已关闭"));
        enums.put("alertLevels", Map.of("INFO", "提示", "WARN", "预警", "CRITICAL", "严重"));
        enums.put("alertActions", Map.of("ACK", "确认", "ESCALATE", "升级", "CLOSE", "关闭"));
        enums.put("alertTransitions", ALERT_TRANSITIONS);
        enums.put("silenceStatuses", Map.of("ACTIVE", "生效中", "CANCELLED", "已撤销"));
        enums.put("silenceEffective", Map.of(true, "已静默", false, "未静默"));
        enums.put("healthLevels", Map.of("HEALTHY", "健康", "WARN", "需关注", "DEGRADED", "降级"));
        enums.put("ticketStatuses", Map.of(
                "OPEN", "待处理", "ASSIGNED", "已指派", "IN_APPROVAL", "审批中",
                "RESOLVED", "已解决", "CLOSED", "已关闭"));
        enums.put("csvKinds", CSV_KINDS);
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        out.put("warehouses", warehouses);

        out.put("defaultThresholdMs", DEFAULT_THRESHOLD_MS);
        out.put("currentThresholdMs", thresholdOf(null));
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("ownerScope", allowedOwners == null ? "ALL" : allowedOwners.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        out.put("version", "V6.2");
        out.put("invariant", "只读查询 + 幂等运维动作，不写库存数量");
        return out;
    }

    // ==================== F-02 链路 span 采集与链路树 ====================

    public Map<String, Object> traceSpanSave(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_TRACE_SPAN_SAVE", () -> {
            String traceId = requireStr(b, "traceId");
            String spanId = requireStr(b, "spanId");
            String parentSpanId = str(b, "parentSpanId");
            String service = requireStr(b, "service");
            String method = str(b, "method") == null ? "GET" : str(b, "method").trim().toUpperCase();
            String path = requireStr(b, "path");
            if (!List.of("GET", "POST", "PUT", "DELETE", "SQL", "MQ").contains(method)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "method 不在允许范围：" + method);
            }
            Integer httpStatus = intOf(b, "httpStatus");
            Long durationMs = lng(b, "durationMs");
            if (durationMs == null || durationMs < 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "durationMs 必须为非负整数");
            }
            String errorMsg = str(b, "errorMsg");
            long wh = lng(b, "warehouseId") == null ? 0L : lng(b, "warehouseId");
            long owner = lng(b, "ownerId") == null ? 0L : lng(b, "ownerId");
            assertWriteScope(wh, owner);
            String startTime = str(b, "startTime");
            if (count("SELECT COUNT(*) FROM wms_trace_span WHERE trace_id = ? AND span_id = ?", traceId, spanId) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "同 traceId+spanId 已登记");
            }
            long id = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_trace_span
                      (id, trace_id, span_id, parent_span_id, service, method, path, http_status,
                       duration_ms, error_msg, warehouse_id, owner_id, request_id, start_time, create_by, create_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                    """, id, traceId, spanId, parentSpanId, service, method, path, httpStatus,
                    durationMs.intValue(), errorMsg, wh, owner, reqId,
                    startTime == null ? LocalDateTime.now().format(TS_FMT) : startTime, operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("traceId", traceId);
            r.put("spanId", spanId);
            r.put("parentSpanId", parentSpanId);
            r.put("service", service);
            r.put("method", method);
            r.put("path", path);
            r.put("httpStatus", httpStatus);
            r.put("durationMs", durationMs);
            r.put("errorMsg", errorMsg);
            r.put("warehouseId", String.valueOf(wh));
            r.put("ownerId", String.valueOf(owner));
            return r;
        });
    }

    public Map<String, Object> traceSpanPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "trace_id", str(b, "traceId"), false);
        appendText(where, args, "service", str(b, "service"), false);
        appendText(where, args, "path", str(b, "path"), true);
        appendText(where, args, "method", str(b, "method"), false);
        if (intOf(b, "httpStatus") != null) {
            where.append(" AND http_status = ? ");
            args.add(intOf(b, "httpStatus"));
        }
        if ("1".equals(str(b, "errorOnly")) || Boolean.TRUE.equals(b.get("errorOnly"))) {
            where.append(" AND error_msg IS NOT NULL AND error_msg <> '' ");
        }
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND owner_id = ? "); args.add(owner); }
        appendScopes(where, args, "owner_id", "warehouse_id");
        String from = str(b, "startTimeFrom");
        String to = str(b, "startTimeTo");
        if (from != null) { where.append(" AND start_time >= ? "); args.add(normalizeTime(from, false)); }
        if (to != null) { where.append(" AND start_time <= ? "); args.add(normalizeTime(to, true)); }
        String base = " FROM wms_trace_span ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT * " + base + where + " ORDER BY start_time DESC, id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> traceTree(Map<String, Object> b) {
        String traceId = requireStr(b, "traceId");
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE trace_id = ? ");
        List<Object> args = new ArrayList<>(List.of(traceId));
        appendScopes(where, args, "owner_id", "warehouse_id");
        List<Map<String, Object>> flat = rows("SELECT * FROM wms_trace_span " + where + " ORDER BY start_time ASC, id ASC",
                args.toArray());
        Map<String, Map<String, Object>> bySpan = new LinkedHashMap<>();
        for (Map<String, Object> s : flat) {
            Map<String, Object> node = new LinkedHashMap<>(s);
            node.put("children", new ArrayList<Map<String, Object>>());
            bySpan.put(String.valueOf(s.get("spanId")), node);
        }
        List<Map<String, Object>> roots = new ArrayList<>();
        Set<String> rootsOrAttached = new HashSet<>();
        // 第一轮：识别根跨度（无父、自指或父不在本链路内）
        for (Map<String, Object> node : bySpan.values()) {
            Object pid = node.get("parentSpanId");
            String parent = pid == null || String.valueOf(pid).isEmpty() ? null : String.valueOf(pid);
            if (parent == null || parent.equals(String.valueOf(node.get("spanId"))) || !bySpan.containsKey(parent)) {
                roots.add(node);
                rootsOrAttached.add(String.valueOf(node.get("spanId")));
            }
        }
        // 第二轮：BFS 挂接父子关系，环安全（已挂接集合防死循环）
        List<Map<String, Object>> queue = new ArrayList<>(roots);
        while (!queue.isEmpty()) {
            Map<String, Object> current = queue.remove(0);
            String currentId = String.valueOf(current.get("spanId"));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> children = (List<Map<String, Object>>) current.get("children");
            for (Map<String, Object> candidate : bySpan.values()) {
                String cid = String.valueOf(candidate.get("spanId"));
                if (rootsOrAttached.contains(cid)) continue;
                if (currentId.equals(String.valueOf(candidate.get("parentSpanId")))) {
                    children.add(candidate);
                    rootsOrAttached.add(cid);
                    queue.add(candidate);
                }
            }
        }
        // 环安全：剩余环内节点统一挂到根列表，避免链路树丢失
        for (Map<String, Object> node : bySpan.values()) {
            if (!rootsOrAttached.contains(String.valueOf(node.get("spanId")))) {
                roots.add(node);
            }
        }
        long maxDuration = 0;
        long totalDuration = 0;
        int errors = 0;
        for (Map<String, Object> s : flat) {
            long d = s.get("durationMs") == null ? 0 : ((Number) s.get("durationMs")).longValue();
            maxDuration = Math.max(maxDuration, d);
            totalDuration += d;
            if (StringUtils.hasText(String.valueOf(s.get("errorMsg") == null ? "" : s.get("errorMsg")))) errors++;
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("traceId", traceId);
        r.put("total", flat.size());
        r.put("rootCount", roots.size());
        r.put("roots", roots);
        r.put("flat", flat);
        r.put("maxDurationMs", maxDuration);
        r.put("totalDurationMs", totalDuration);
        r.put("errorCount", errors);
        return r;
    }

    public Map<String, Object> traceSpanDetail(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE id = ? ");
        List<Object> args = new ArrayList<>(List.of(lng(b, "id")));
        appendScopes(where, args, "owner_id", "warehouse_id");
        Map<String, Object> row = one("SELECT * FROM wms_trace_span " + where, args.toArray());
        if (row == null) throw new BusinessException(BizCode.NOT_FOUND, "链路跨度不存在或不在数据范围内");
        return row;
    }

    // ==================== F-03 慢 SQL 阈值、登记、检索、TopN ====================

    public Map<String, Object> slowSqlThreshold(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        String key = str(b, "service") == null ? "DEFAULT" : str(b, "service").trim();
        int threshold = thresholdOf(key);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("scope", key);
        r.put("thresholdMs", threshold);
        r.put("defaultThresholdMs", DEFAULT_THRESHOLD_MS);
        r.put("dictCode", DICT_CODE);
        r.put("persisted", count("SELECT COUNT(*) FROM sys_dict_data WHERE dict_code = ? AND dict_value = ? AND deleted = 0",
                DICT_CODE, key) > 0);
        return r;
    }

    public Map<String, Object> slowSqlThresholdSave(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_SLOW_SQL_THRESHOLD_SAVE", () -> {
            Integer threshold = intOf(b, "thresholdMs");
            if (threshold == null || threshold < 1 || threshold > 600000) {
                throw new BusinessException(BizCode.BIZ_FAIL, "thresholdMs 必须为 1~600000 的整数");
            }
            String key = str(b, "service") == null ? "DEFAULT" : str(b, "service").trim();
            assertWriteScope(lng(b, "warehouseId"), lng(b, "ownerId"));
            Map<String, Object> existing = one("""
                    SELECT id FROM sys_dict_data
                    WHERE dict_code = ? AND dict_value = ? AND deleted = 0 ORDER BY id LIMIT 1
                    """, DICT_CODE, key);
            long id;
            if (existing != null) {
                id = toLong(existing.get("id"));
                int n = update("UPDATE sys_dict_data SET dict_label = ?, update_time = NOW() WHERE id = ? AND deleted = 0",
                        String.valueOf(threshold), id);
                if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "慢 SQL 阈值更新失败");
            } else {
                id = IdWorker.getId();
                // sys_dict_data.create_by 是 bigint（用户数字ID），不写字符串审计人
                jdbcTemplate.update("""
                        INSERT INTO sys_dict_data (id, dict_code, dict_value, dict_label, sort)
                        VALUES (?, ?, ?, ?, 1)
                        """, id, DICT_CODE, key, String.valueOf(threshold));
            }
            return Map.of("id", String.valueOf(id), "scope", key, "thresholdMs", threshold,
                    "dictCode", DICT_CODE, "note", "阈值仅影响登记判定，不写库存数量");
        });
    }

    public Map<String, Object> slowSqlRecord(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_SLOW_SQL_RECORD", () -> {
            String sqlHash = requireStr(b, "sqlHash");
            String sqlText = requireStr(b, "sqlText");
            Long durationMs = lng(b, "durationMs");
            if (durationMs == null || durationMs < 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "durationMs 必须为非负整数");
            }
            Long rowsExamined = lng(b, "rowsExamined") == null ? 0L : lng(b, "rowsExamined");
            String service = str(b, "service") == null ? "wms-inventory" : str(b, "service").trim();
            long wh = lng(b, "warehouseId") == null ? 0L : lng(b, "warehouseId");
            long owner = lng(b, "ownerId") == null ? 0L : lng(b, "ownerId");
            assertWriteScope(wh, owner);
            int threshold = thresholdOf(service);
            if (durationMs.intValue() < threshold) {
                throw new BusinessException(BizCode.BIZ_FAIL, "未达到慢 SQL 阈值 " + threshold + "ms");
            }
            long id = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_slow_sql_log
                      (id, sql_hash, sql_text, params_summary, duration_ms, rows_examined, service,
                       threshold_ms, warehouse_id, owner_id, request_id, recorded_at, create_by, create_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                    """, id, sqlHash, sqlText, str(b, "paramsSummary"), durationMs.intValue(),
                    rowsExamined.intValue(), service, threshold, wh, owner, reqId,
                    str(b, "recordedAt") == null ? LocalDateTime.now().format(TS_FMT) : str(b, "recordedAt"), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("sqlHash", sqlHash);
            r.put("durationMs", durationMs);
            r.put("rowsExamined", rowsExamined);
            r.put("service", service);
            r.put("thresholdMs", threshold);
            r.put("isSlow", true);
            r.put("warehouseId", String.valueOf(wh));
            r.put("ownerId", String.valueOf(owner));
            return r;
        });
    }

    public Map<String, Object> slowSqlPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "sql_hash", str(b, "sqlHash"), true);
        appendText(where, args, "service", str(b, "service"), false);
        if (lng(b, "minDurationMs") != null) { where.append(" AND duration_ms >= ? "); args.add(lng(b, "minDurationMs").intValue()); }
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND owner_id = ? "); args.add(owner); }
        appendScopes(where, args, "owner_id", "warehouse_id");
        if (str(b, "recordedFrom") != null) { where.append(" AND recorded_at >= ? "); args.add(str(b, "recordedFrom")); }
        if (str(b, "recordedTo") != null) { where.append(" AND recorded_at <= ? "); args.add(str(b, "recordedTo")); }
        String base = " FROM wms_slow_sql_log ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT * " + base + where + " ORDER BY duration_ms DESC, id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> slowSqlTop(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        int topN = Math.min(100, Math.max(1, lng(b, "topN") == null ? 10 : lng(b, "topN").intValue()));
        List<Map<String, Object>> raw = slowSqlRows(b);
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        for (Map<String, Object> r : raw) {
            groups.computeIfAbsent(String.valueOf(r.get("sqlHash")), k -> new ArrayList<>()).add(r);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : groups.entrySet()) {
            List<Map<String, Object>> list = e.getValue();
            List<Integer> durations = list.stream().map(r -> ((Number) r.get("durationMs")).intValue()).sorted().toList();
            int sum = durations.stream().mapToInt(Integer::intValue).sum();
            long rowsExamined = list.stream().mapToLong(r -> ((Number) r.get("rowsExamined")).longValue()).sum();
            int maxThreshold = list.stream().mapToInt(r -> ((Number) r.get("thresholdMs")).intValue()).max().orElse(DEFAULT_THRESHOLD_MS);
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("sqlHash", e.getKey());
            g.put("sqlText", list.get(0).get("sqlText"));
            g.put("service", list.get(0).get("service"));
            g.put("count", list.size());
            g.put("avgDurationMs", plain(BigDecimal.valueOf(sum).divide(BigDecimal.valueOf(list.size()), 2, RoundingMode.HALF_UP)));
            g.put("maxDurationMs", durations.get(durations.size() - 1));
            g.put("p95DurationMs", p95(durations));
            g.put("sumRowsExamined", rowsExamined);
            g.put("thresholdMs", maxThreshold);
            g.put("lastRecordedAt", list.get(list.size() - 1).get("recordedAt"));
            out.add(g);
        }
        out.sort(Comparator.comparing((Map<String, Object> g) -> new BigDecimal(String.valueOf(g.get("avgDurationMs"))))
                .reversed().thenComparing(g -> ((Number) g.get("count")).intValue(), Comparator.reverseOrder()));
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("topN", topN);
        r.put("totalGroups", out.size());
        r.put("groups", out.stream().limit(topN).toList());
        return r;
    }

    private List<Map<String, Object>> slowSqlRows(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "service", str(b, "service"), false);
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND owner_id = ? "); args.add(owner); }
        appendScopes(where, args, "owner_id", "warehouse_id");
        if (lng(b, "minDurationMs") != null) { where.append(" AND duration_ms >= ? "); args.add(lng(b, "minDurationMs").intValue()); }
        return rows("SELECT * FROM wms_slow_sql_log " + where + " ORDER BY recorded_at DESC, id DESC", args.toArray());
    }

    private int thresholdOf(String service) {
        String key = service == null || service.isBlank() ? "DEFAULT" : service.trim();
        Integer v = queryInt("""
                SELECT CAST(dict_label AS UNSIGNED) FROM sys_dict_data
                WHERE dict_code = ? AND dict_value = ? AND deleted = 0 ORDER BY id DESC LIMIT 1
                """, DICT_CODE, key);
        if (v == null) {
            v = queryInt("""
                    SELECT CAST(dict_label AS UNSIGNED) FROM sys_dict_data
                    WHERE dict_code = ? AND dict_value = 'DEFAULT' AND deleted = 0 ORDER BY id DESC LIMIT 1
                    """, DICT_CODE);
        }
        return v == null || v < 1 ? DEFAULT_THRESHOLD_MS : v;
    }

    // ==================== F-04 死信台账与幂等重放 ====================

    public Map<String, Object> dlqPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "d.status", str(b, "status"), false);
        appendText(where, args, "d.source", str(b, "source"), false);
        // 消息号精确匹配：避免 'V62-xxx-EVENT' 的 LIKE 同时命中 'V62-xxx-EVENT2'
        appendText(where, args, "d.message_no", str(b, "messageNo"), false);
        appendText(where, args, "d.biz_key", str(b, "bizKey"), true);
        Long owner = lng(b, "ownerId");
        if (owner != null) where.append(" AND (d.owner_id = 0 OR d.owner_id = ?) ").append(owner);
        appendScopes(where, args, "d.owner_id", "0");
        String base = " FROM wms_dead_letter d ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT d.* " + base + where + " ORDER BY d.id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> dlqReplay(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_DLQ_REPLAY", () -> {
            String messageId = requireStr(b, "messageId");
            String reason = requireStr(b, "replayReason");
            String topic = str(b, "topic") == null ? "wms.dlq" : str(b, "topic").trim();
            long wh = lng(b, "warehouseId") == null ? 0L : lng(b, "warehouseId");
            Map<String, Object> letter = one("""
                    SELECT * FROM wms_dead_letter
                    WHERE deleted = 0 AND (message_no = ? OR biz_key = ?) ORDER BY id LIMIT 1
                    """, messageId, messageId);
            long owner = lng(b, "ownerId") == null
                    ? (letter == null || letter.get("ownerId") == null ? 0L : toLong(letter.get("ownerId")))
                    : lng(b, "ownerId");
            assertWriteScope(wh, owner);
            if (letter == null) throw new BusinessException(BizCode.NOT_FOUND, "死信消息不存在：" + messageId);
            String status = str(letter, "status");
            if (!"OPEN".equals(status)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "死信状态不允许重放：" + status);
            }
            long letterId = toLong(letter.get("id"));
            int n = update("""
                    UPDATE wms_dead_letter
                    SET status = 'REPLAYED', replayed_by = ?, replayed_at = NOW(), update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = 'OPEN' AND deleted = 0
                    """, operator(), operator(), letterId);
            if (n != 1) throw new BusinessException(BizCode.BIZ_FAIL, "死信状态跃迁失败");
            long auditId = IdWorker.getId();
            String messageNo = str(letter, "messageNo") == null ? messageId : str(letter, "messageNo");
            String resultMsg = "已登记重放申请并交既有 MQ 补偿链路执行，库存数量未变更";
            // 只追加审计行：无 deleted 列、无改删端点
            jdbcTemplate.update("""
                    INSERT INTO wms_dlq_replay
                      (id, message_id, topic, original_payload, replay_reason, status, replay_by,
                       replayed_at, request_id, result_msg, warehouse_id, owner_id, create_time)
                    VALUES (?, ?, ?, ?, ?, 'REPLAYED', ?, NOW(), ?, ?, ?, ?, NOW())
                    """, auditId, messageNo, topic, str(letter, "payload"), reason, operator(),
                    reqId, resultMsg, wh, owner);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(auditId));
            r.put("messageId", messageNo);
            r.put("topic", topic);
            r.put("status", "REPLAYED");
            r.put("replayReason", reason);
            r.put("replayBy", operator());
            r.put("replayedAt", LocalDateTime.now().format(TS_FMT));
            r.put("requestId", reqId);
            r.put("resultMsg", resultMsg);
            r.put("inventoryWritten", false);
            return r;
        });
    }

    public Map<String, Object> dlqReplayPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "message_id", str(b, "messageId"), true);
        appendText(where, args, "status", str(b, "status"), false);
        appendText(where, args, "replay_by", str(b, "replayBy"), false);
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND owner_id = ? "); args.add(owner); }
        appendScopes(where, args, "owner_id", "warehouse_id");
        // 只追加表：查询不拼 deleted = 0
        String base = " FROM wms_dlq_replay ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT * " + base + where + " ORDER BY replayed_at DESC, id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> dlqReplayDetail(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE id = ? ");
        List<Object> args = new ArrayList<>(List.of(lng(b, "id")));
        appendScopes(where, args, "owner_id", "warehouse_id");
        Map<String, Object> row = one("SELECT * FROM wms_dlq_replay " + where, args.toArray());
        if (row == null) throw new BusinessException(BizCode.NOT_FOUND, "死信重放记录不存在或不在数据范围内");
        return row;
    }

    // ==================== F-05 告警静默窗口 ====================

    public Map<String, Object> silenceCreate(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_SILENCE_CREATE", () -> {
            String alertCode = str(b, "alertCode") == null ? "*" : str(b, "alertCode").trim();
            long wh = lng(b, "scopeWarehouseId") == null ? 0L : lng(b, "scopeWarehouseId");
            long owner = lng(b, "scopeOwnerId") == null ? 0L : lng(b, "scopeOwnerId");
            assertWriteScope(wh, owner);
            String reason = requireStr(b, "reason");
            String from = normalizeTime(requireStr(b, "silenceFrom"), false);
            String to = normalizeTime(requireStr(b, "silenceTo"), false);
            if (from.compareTo(to) >= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "silenceTo 必须晚于 silenceFrom");
            }
            long id = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_alert_silence
                      (id, alert_code, scope_warehouse_id, scope_owner_id, silence_from, silence_to,
                       reason, created_by, status, request_id, create_time, update_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'ACTIVE', ?, NOW(), NOW())
                    """, id, alertCode, wh, owner, from, to, reason, operator(), reqId);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("alertCode", alertCode);
            r.put("scopeWarehouseId", String.valueOf(wh));
            r.put("scopeOwnerId", String.valueOf(owner));
            r.put("silenceFrom", from);
            r.put("silenceTo", to);
            r.put("reason", reason);
            r.put("createdBy", operator());
            r.put("status", "ACTIVE");
            return r;
        });
    }

    public Map<String, Object> silenceRevoke(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_SILENCE_REVOKE", () -> {
            Long id = lng(b, "id");
            if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
            Map<String, Object> row = one("SELECT * FROM wms_alert_silence WHERE id = ?", id);
            if (row == null) throw new BusinessException(BizCode.NOT_FOUND, "静默窗口不存在：" + id);
            assertWriteScope(toLong(row.get("scopeWarehouseId")), toLong(row.get("scopeOwnerId")));
            int n = update("""
                    UPDATE wms_alert_silence
                    SET status = 'CANCELLED', revoked_by = ?, revoked_at = NOW(), update_time = NOW()
                    WHERE id = ? AND status = 'ACTIVE'
                    """, operator(), id);
            if (n != 1) throw new BusinessException(BizCode.BIZ_FAIL, "静默窗口状态不允许撤销");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("status", "CANCELLED");
            r.put("revokedBy", operator());
            r.put("revokedAt", LocalDateTime.now().format(TS_FMT));
            return r;
        });
    }

    public Map<String, Object> silencePage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "status", str(b, "status"), false);
        appendText(where, args, "alert_code", str(b, "alertCode"), false);
        Long wh = lng(b, "scopeWarehouseId");
        Long owner = lng(b, "scopeOwnerId");
        if (wh != null) { where.append(" AND scope_warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND scope_owner_id = ? "); args.add(owner); }
        if ("1".equals(str(b, "activeOnly")) || Boolean.TRUE.equals(b.get("activeOnly"))) {
            where.append(" AND status = 'ACTIVE' AND silence_from <= NOW() AND silence_to >= NOW() ");
        }
        appendScopes(where, args, "scope_owner_id", "scope_warehouse_id");
        String base = " FROM wms_alert_silence ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT * " + base + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> silenceEffective(Map<String, Object> b) {
        String alertCode = str(b, "alertCode") == null ? "*" : str(b, "alertCode").trim();
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        assertQueryScope(wh, owner);
        String at = str(b, "atTime") == null ? LocalDateTime.now().format(TS_FMT) : normalizeTime(str(b, "atTime"), false);
        StringBuilder where = new StringBuilder(" WHERE status = 'ACTIVE' AND silence_from <= ? AND silence_to >= ? ");
        List<Object> args = new ArrayList<>(List.of(at, at));
        appendScopes(where, args, "scope_owner_id", "scope_warehouse_id");
        List<Map<String, Object>> all = rows("SELECT * FROM wms_alert_silence " + where + " ORDER BY id DESC", args.toArray());
        List<Map<String, Object>> matched = all.stream().filter(w -> {
            String code = str(w, "alertCode");
            long sw = toLong(w.get("scopeWarehouseId"));
            long so = toLong(w.get("scopeOwnerId"));
            if (!"*".equals(code) && !code.equals(alertCode)) return false;
            if (sw != 0 && wh != null && sw != wh) return false;
            if (so != 0 && owner != null && so != owner) return false;
            return true;
        }).toList();
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("silenced", !matched.isEmpty());
        r.put("matchedCount", matched.size());
        r.put("windows", matched);
        r.put("checkedAt", at);
        r.put("alertCode", alertCode);
        r.put("warehouseId", wh == null ? "0" : String.valueOf(wh));
        r.put("ownerId", owner == null ? "0" : String.valueOf(owner));
        return r;
    }

    private List<Map<String, Object>> activeSilenceWindows() {
        StringBuilder where = new StringBuilder(" WHERE status = 'ACTIVE' AND silence_from <= NOW() AND silence_to >= NOW() ");
        List<Object> args = new ArrayList<>();
        appendScopes(where, args, "scope_owner_id", "scope_warehouse_id");
        return rows("SELECT * FROM wms_alert_silence " + where + " ORDER BY id DESC", args.toArray());
    }

    private static boolean matchSilence(List<Map<String, Object>> windows, String alertCode,
                                        String eventNo, Long warehouseId) {
        for (Map<String, Object> w : windows) {
            String code = str(w, "alertCode");
            long sw = toLong(w.get("scopeWarehouseId"));
            if (!"*".equals(code) && !code.equals(alertCode) && !code.equals(eventNo)) continue;
            if (sw != 0 && warehouseId != null && sw != warehouseId) continue;
            if (sw != 0 && warehouseId == null) continue;
            return true;
        }
        return false;
    }

    // ==================== F-06 告警确认/升级/关闭状态机 ====================

    public Map<String, Object> alertPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE e.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "e.status", str(b, "status"), false);
        appendText(where, args, "e.level", str(b, "level"), false);
        appendText(where, args, "e.rule_type", str(b, "ruleType"), false);
        appendText(where, args, "e.event_no", str(b, "eventNo"), true);
        Long wh = lng(b, "warehouseId");
        if (wh != null) { where.append(" AND COALESCE(r.warehouse_id, 0) = ? "); args.add(wh); }
        Long owner = lng(b, "ownerId");
        // wms_alert_event / wms_alert_rule 均无货主维度，货主过滤按 0 比对（参数化，避免占位符与 args 错位）
        if (owner != null) { where.append(" AND 0 = ? "); args.add(owner); }
        appendScopes(where, args, "0", "COALESCE(r.warehouse_id, 0)");
        String base = " FROM wms_alert_event e LEFT JOIN wms_alert_rule r ON r.id = e.rule_id ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("""
                SELECT e.*, r.warehouse_id AS rule_warehouse_id, r.rule_name, 0 AS rule_owner_id
                """ + base + where + " ORDER BY e.id DESC LIMIT ? OFFSET ?", pArgs.toArray());
        List<Map<String, Object>> windows = activeSilenceWindows();
        for (Map<String, Object> rec : recs) {
            rec.put("silenced", matchSilence(windows, str(rec, "ruleType"), str(rec, "eventNo"), toLong(rec.get("ruleWarehouseId"))));
            rec.put("allowedActions", allowedActions(str(rec, "status")));
        }
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> alertDetail(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        Long id = lng(b, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        StringBuilder where = new StringBuilder(" WHERE e.id = ? ");
        List<Object> args = new ArrayList<>(List.of(id));
        appendScopes(where, args, "0", "COALESCE(r.warehouse_id, 0)");
        Map<String, Object> rec = one("""
                SELECT e.*, r.warehouse_id AS rule_warehouse_id, r.rule_name, 0 AS rule_owner_id
                FROM wms_alert_event e LEFT JOIN wms_alert_rule r ON r.id = e.rule_id
                """ + where, args.toArray());
        if (rec == null) throw new BusinessException(BizCode.NOT_FOUND, "告警事件不存在或不在数据范围内");
        rec.put("silenced", matchSilence(activeSilenceWindows(), str(rec, "ruleType"), str(rec, "eventNo"),
                toLong(rec.get("ruleWarehouseId"))));
        rec.put("allowedActions", allowedActions(str(rec, "status")));
        return rec;
    }

    public Map<String, Object> alertAction(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_ALERT_ACTION", () -> {
            Long id = lng(b, "alertId");
            String action = str(b, "action") == null ? null : str(b, "action").trim().toUpperCase();
            if (id == null || !ALERT_TARGETS.containsKey(action)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "alertId 与 action(ACK/ESCALATE/CLOSE) 必填");
            }
            assertWriteScope(lng(b, "warehouseId"), lng(b, "ownerId"));
            StringBuilder eventWhere = new StringBuilder(" WHERE e.id = ? AND e.deleted = 0 ");
            List<Object> eventArgs = new ArrayList<>(List.of(id));
            appendScopes(eventWhere, eventArgs, "0", "COALESCE(r.warehouse_id, 0)");
            Map<String, Object> event = one("""
                    SELECT e.*, r.warehouse_id AS rule_warehouse_id, 0 AS rule_owner_id
                    FROM wms_alert_event e LEFT JOIN wms_alert_rule r ON r.id = e.rule_id
                    """ + eventWhere, eventArgs.toArray());
            if (event == null) throw new BusinessException(BizCode.NOT_FOUND, "告警事件不存在：" + id);
            long ruleWh = toLong(event.get("ruleWarehouseId")) == null ? 0L : toLong(event.get("ruleWarehouseId"));
            long ruleOwner = toLong(event.get("ruleOwnerId")) == null ? 0L : toLong(event.get("ruleOwnerId"));
            warehouseScopeGuard.assertWriteWarehouse(ruleWh == 0 ? null : ruleWh);
            if (ruleOwner != 0) ownerScopeGuard.assertOwnerAllowed(ruleOwner);
            String from = str(event, "status");
            List<String> allowed = ALERT_TRANSITIONS.get(action);
            if (!allowed.contains(from)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "非法告警状态跃迁：" + from + " → " + action);
            }
            String target = ALERT_TARGETS.get(action);
            int n = update("""
                    UPDATE wms_alert_event
                    SET status = ?, last_seen_at = NOW(), update_by = ?, update_time = NOW()
                    WHERE id = ? AND status = ? AND deleted = 0
                    """, target, operator(), id, from);
            if (n != 1) throw new BusinessException(BizCode.BIZ_FAIL, "告警状态跃迁失败");
            if ("ESCALATE".equals(action)) {
                jdbcTemplate.update("""
                        INSERT IGNORE INTO wms_escalation_log
                          (id, rule_id, rule_code, source_type, biz_id, biz_no, escalated_to, notified, remark, created_at)
                        VALUES (?, ?, ?, 'ALERT', ?, ?, ?, 1, ?, NOW())
                        """, IdWorker.getId(), toLong(event.get("ruleId")), str(event, "ruleType"),
                        id, str(event, "eventNo"), operator(), str(b, "reason"));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("eventNo", event.get("eventNo"));
            r.put("action", action);
            r.put("fromStatus", from);
            r.put("toStatus", target);
            r.put("reason", str(b, "reason"));
            r.put("operator", operator());
            r.put("silenced", matchSilence(activeSilenceWindows(), str(event, "ruleType"),
                    str(event, "eventNo"), ruleWh));
            return r;
        });
    }

    private static List<String> allowedActions(String status) {
        if (status == null) return List.of();
        return ALERT_TRANSITIONS.entrySet().stream()
                .filter(e -> e.getValue().contains(status))
                .map(Map.Entry::getKey).toList();
    }

    // ==================== F-07 健康快照与健康分 ====================

    public Map<String, Object> healthSnapshot(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "service", str(b, "service"), false);
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND owner_id = ? "); args.add(owner); }
        appendScopes(where, args, "owner_id", "warehouse_id");
        List<Map<String, Object>> spans = rows("SELECT service, duration_ms, error_msg, warehouse_id, owner_id FROM wms_trace_span "
                + where + " ORDER BY start_time DESC LIMIT 10000", args.toArray());
        int total = spans.size();
        int errors = 0;
        int slow = 0;
        List<Integer> durations = new ArrayList<>();
        Map<String, List<Integer>> byService = new LinkedHashMap<>();
        for (Map<String, Object> s : spans) {
            int d = ((Number) s.get("durationMs")).intValue();
            durations.add(d);
            if (StringUtils.hasText(String.valueOf(s.get("errorMsg") == null ? "" : s.get("errorMsg")))) errors++;
            if (d >= thresholdOf(str(s, "service"))) slow++;
            byService.computeIfAbsent(String.valueOf(s.get("service")), k -> new ArrayList<>()).add(d);
        }
        boolean dbUp = queryInt("SELECT 1") != null;
        long dlqBacklog = count("SELECT COUNT(*) FROM wms_dead_letter WHERE deleted = 0 AND status = 'OPEN'")
                + count("SELECT COUNT(*) FROM wms_mq_dead_letter WHERE replayed = 0");
        long openAlerts = count("SELECT COUNT(*) FROM wms_alert_event WHERE deleted = 0 AND status <> 'CLOSED'");
        double errorRate = total == 0 ? 0.0 : round2(errors * 100.0 / total);
        double slowRate = total == 0 ? 0.0 : round2(slow * 100.0 / total);
        int score = (int) Math.round(Math.max(0, Math.min(100,
                100 - Math.min(50, errorRate * 0.5) - Math.min(20, slowRate * 0.2)
                        - Math.min(15, dlqBacklog) - Math.min(15, openAlerts))));
        String level = score >= 85 ? "HEALTHY" : (score >= 60 ? "WARN" : "DEGRADED");
        List<Map<String, Object>> services = new ArrayList<>();
        for (Map.Entry<String, List<Integer>> e : byService.entrySet()) {
            List<Integer> ds = e.getValue().stream().sorted().toList();
            services.add(Map.of("service", e.getKey(), "count", ds.size(),
                    "avgDurationMs", plain(BigDecimal.valueOf(ds.stream().mapToInt(Integer::intValue).sum())
                            .divide(BigDecimal.valueOf(ds.size()), 2, RoundingMode.HALF_UP)),
                    "p95DurationMs", p95(ds)));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("service", "wms-inventory");
        r.put("checkedAt", LocalDateTime.now().format(TS_FMT));
        r.put("dbUp", dbUp);
        r.put("status", dbUp ? "UP" : "DEGRADED");
        r.put("score", score);
        r.put("level", level);
        r.put("spanTotal", total);
        r.put("errorCount", errors);
        r.put("errorRatePct", errorRate);
        r.put("slowCount", slow);
        r.put("avgDurationMs", durations.isEmpty() ? 0 : plain(BigDecimal.valueOf(
                durations.stream().mapToInt(Integer::intValue).sum())
                .divide(BigDecimal.valueOf(durations.size()), 2, RoundingMode.HALF_UP)));
        r.put("p95DurationMs", p95(durations));
        r.put("deadBacklog", dlqBacklog);
        r.put("openAlerts", openAlerts);
        r.put("services", services);
        r.put("formula", "100 - min(50,errorRate*0.5) - min(20,slowRate*0.2) - min(15,deadBacklog) - min(15,openAlerts)");
        r.put("note", "只读聚合既有健康端点概念，不写库存数量");
        return r;
    }

    // ==================== F-08 运维处置工单与只追加留痕 ====================

    public Map<String, Object> ticketCreate(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_TICKET_CREATE", () -> {
            String title = requireStr(b, "title");
            String content = str(b, "content");
            long wh = lng(b, "warehouseId") == null ? 0L : lng(b, "warehouseId");
            long owner = lng(b, "ownerId") == null ? 0L : lng(b, "ownerId");
            assertWriteScope(wh, owner);
            int priority = lng(b, "priority") == null ? 1 : lng(b, "priority").intValue();
            long id = IdWorker.getId();
            String no = "OPS-" + LocalDateTime.now().format(NO_FMT)
                    + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
            jdbcTemplate.update("""
                    INSERT INTO wms_exception_order
                      (id, exception_no, exception_type, warehouse_id, ref_order_type, ref_order_no,
                       title, content, status, approval_status, priority, request_id, create_by, create_time, update_time)
                    VALUES (?, ?, 'OPS_INCIDENT', ?, 'OPS', ?, ?, ?, 'OPEN', '0', ?, ?, ?, NOW(), NOW())
                    """, id, no, wh, str(b, "refOrderNo"), title, content, priority, reqId, operator());
            // 只追加处置留痕首条
            jdbcTemplate.update("""
                    INSERT INTO wms_exception_log
                      (id, exception_id, action, from_status, to_status, operator, comment, create_time)
                    VALUES (?, ?, 'REGISTER', NULL, 'OPEN', ?, ?, NOW())
                    """, IdWorker.getId(), id, operator(), "运维处置工单创建：" + title);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("exceptionNo", no);
            r.put("exceptionType", "OPS_INCIDENT");
            r.put("title", title);
            r.put("status", "OPEN");
            r.put("priority", priority);
            r.put("warehouseId", String.valueOf(wh));
            r.put("ownerId", String.valueOf(owner));
            return r;
        });
    }

    public Map<String, Object> ticketPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND exception_type = 'OPS_INCIDENT' ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "status", str(b, "status"), false);
        appendText(where, args, "title", str(b, "title"), true);
        Long wh = lng(b, "warehouseId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        appendScopes(where, args, "0", "warehouse_id");
        String base = " FROM wms_exception_order ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT * " + base + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    public Map<String, Object> ticketLog(Map<String, Object> b) {
        String reqId = requireRequestId(b);
        return idempotent(reqId, "V62_TICKET_LOG", () -> {
            Long ticketId = lng(b, "ticketId");
            String comment = requireStr(b, "comment");
            if (ticketId == null) throw new BusinessException(BizCode.BIZ_FAIL, "ticketId 必填");
            String action = str(b, "action") == null ? "COMMENT" : str(b, "action").trim().toUpperCase();
            assertWriteScope(lng(b, "warehouseId"), lng(b, "ownerId"));
            Map<String, Object> ticket = one("""
                    SELECT * FROM wms_exception_order
                    WHERE id = ? AND deleted = 0 AND exception_type = 'OPS_INCIDENT'
                    """, ticketId);
            if (ticket == null) throw new BusinessException(BizCode.NOT_FOUND, "运维处置工单不存在：" + ticketId);
            long wh = toLong(ticket.get("warehouseId")) == null ? 0L : toLong(ticket.get("warehouseId"));
            warehouseScopeGuard.assertWriteWarehouse(wh == 0 ? null : wh);
            long id = IdWorker.getId();
            // 只追加，无改删端点
            jdbcTemplate.update("""
                    INSERT INTO wms_exception_log
                      (id, exception_id, action, from_status, to_status, operator, comment, create_time)
                    VALUES (?, ?, ?, ?, ?, ?, ?, NOW())
                    """, id, ticketId, action, str(ticket, "status"), str(b, "toStatus"), operator(), comment);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("ticketId", String.valueOf(ticketId));
            r.put("action", action);
            r.put("fromStatus", ticket.get("status"));
            r.put("toStatus", str(b, "toStatus"));
            r.put("comment", comment);
            r.put("operator", operator());
            r.put("appendOnly", true);
            return r;
        });
    }

    public Map<String, Object> ticketLogPage(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder("""
                WHERE l.exception_id IN
                  (SELECT id FROM wms_exception_order WHERE exception_type = 'OPS_INCIDENT' AND deleted = 0)
                """);
        List<Object> args = new ArrayList<>();
        if (lng(b, "ticketId") != null) { where.append(" AND l.exception_id = ? "); args.add(lng(b, "ticketId")); }
        appendText(where, args, "l.action", str(b, "action"), false);
        // 处置留痕只追加：查询不拼 deleted = 0
        String base = " FROM wms_exception_log l ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pArgs = new ArrayList<>(args);
        pArgs.add(pageSize(b));
        pArgs.add((pageNum(b) - 1) * pageSize(b));
        List<Map<String, Object>> recs = rows("SELECT l.* " + base + where + " ORDER BY l.id DESC LIMIT ? OFFSET ?",
                pArgs.toArray());
        return pageResult(total, pageNum(b), pageSize(b), recs);
    }

    // ==================== F-09 运维看板 ====================

    public Map<String, Object> dashboardOverview(Map<String, Object> b) {
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        Long wh = lng(b, "warehouseId");
        Long owner = lng(b, "ownerId");
        if (wh != null) { where.append(" AND warehouse_id = ? "); args.add(wh); }
        if (owner != null) { where.append(" AND owner_id = ? "); args.add(owner); }
        appendScopes(where, args, "owner_id", "warehouse_id");
        List<Map<String, Object>> spans = rows("SELECT duration_ms, error_msg, service FROM wms_trace_span "
                + where + " ORDER BY start_time DESC LIMIT 10000", args.toArray());
        List<Integer> durations = new ArrayList<>();
        int errors = 0;
        for (Map<String, Object> s : spans) {
            durations.add(((Number) s.get("durationMs")).intValue());
            if (StringUtils.hasText(String.valueOf(s.get("errorMsg") == null ? "" : s.get("errorMsg")))) errors++;
        }
        int topN = Math.min(20, Math.max(1, lng(b, "topN") == null ? 5 : lng(b, "topN").intValue()));
        Map<String, Object> top = slowSqlTop(Map.of("topN", topN,
                "warehouseId", wh == null ? "" : wh, "ownerId", owner == null ? "" : owner));
        long dlqBacklog = count("SELECT COUNT(*) FROM wms_dead_letter WHERE deleted = 0 AND status = 'OPEN'")
                + count("SELECT COUNT(*) FROM wms_mq_dead_letter WHERE replayed = 0");
        Map<String, Object> alertsByLevel = new LinkedHashMap<>();
        for (String lv : List.of("INFO", "WARN", "CRITICAL")) {
            alertsByLevel.put(lv, count("SELECT COUNT(*) FROM wms_alert_event WHERE deleted = 0 AND status <> 'CLOSED' AND level = ?", lv));
        }
        Map<String, Object> alertsByStatus = new LinkedHashMap<>();
        for (String st : List.of("OPEN", "ACK", "ESCALATED", "CLOSED")) {
            alertsByStatus.put(st, count("SELECT COUNT(*) FROM wms_alert_event WHERE deleted = 0 AND status = ?", st));
        }
        Map<String, Object> health = healthSnapshot(b);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("generatedAt", LocalDateTime.now().format(TS_FMT));
        r.put("spanTotal", spans.size());
        r.put("p95DurationMs", p95(durations));
        r.put("avgDurationMs", health.get("avgDurationMs"));
        r.put("errorCount", errors);
        r.put("errorRatePct", spans.isEmpty() ? 0.0 : round2(errors * 100.0 / spans.size()));
        r.put("slowSqlTopN", top.get("groups"));
        r.put("dlqBacklog", dlqBacklog);
        r.put("replayedTotal", count("SELECT COUNT(*) FROM wms_dlq_replay"));
        r.put("alertsByLevel", alertsByLevel);
        r.put("alertsByStatus", alertsByStatus);
        r.put("activeSilenceCount", activeSilenceWindows().size());
        r.put("openTicketCount", count("SELECT COUNT(*) FROM wms_exception_order WHERE deleted = 0 AND exception_type = 'OPS_INCIDENT' AND status <> 'CLOSED'"));
        r.put("healthScore", health.get("score"));
        r.put("healthLevel", health.get("level"));
        r.put("readonly", true);
        return r;
    }

    // ==================== F-10 只读 CSV 导出 ====================

    public Map<String, Object> exportCsv(Map<String, Object> b) {
        String kind = str(b, "kind") == null ? "TRACE" : str(b, "kind").trim().toUpperCase();
        if (!CSV_KINDS.contains(kind)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "kind 不在允许范围：" + CSV_KINDS);
        }
        assertQueryScope(lng(b, "warehouseId"), lng(b, "ownerId"));
        int limit = Math.min(2000, Math.max(1, lng(b, "limit") == null ? 500 : lng(b, "limit").intValue()));
        List<String> header;
        List<List<Object>> lines;
        switch (kind) {
            case "TRACE" -> {
                StringBuilder w = new StringBuilder(" WHERE 1 = 1 ");
                List<Object> a = new ArrayList<>();
                appendText(w, a, "trace_id", str(b, "traceId"), false);
                appendText(w, a, "service", str(b, "service"), false);
                appendScopes(w, a, "owner_id", "warehouse_id");
                List<Map<String, Object>> rs = rows("SELECT * FROM wms_trace_span " + w + " ORDER BY id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "traceId", "spanId", "parentSpanId", "service", "method", "path",
                        "httpStatus", "durationMs", "errorMsg", "warehouseId", "ownerId", "startTime");
                lines = toLines(rs, header);
            }
            case "SLOW_SQL" -> {
                List<Map<String, Object>> rs = slowSqlRows(b);
                header = List.of("id", "sqlHash", "sqlText", "paramsSummary", "durationMs", "rowsExamined",
                        "service", "thresholdMs", "warehouseId", "ownerId", "recordedAt");
                lines = toLines(rs.stream().limit(limit).toList(), header);
            }
            case "DLQ" -> {
                StringBuilder w = new StringBuilder(" WHERE deleted = 0 ");
                List<Object> a = new ArrayList<>();
                appendText(w, a, "status", str(b, "status"), false);
                appendScopes(w, a, "owner_id", "0");
                List<Map<String, Object>> rs = rows("SELECT * FROM wms_dead_letter " + w + " ORDER BY id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "source", "messageNo", "bizKey", "ownerId", "payload", "errorMsg",
                        "status", "replayedBy", "replayedAt", "createTime");
                lines = toLines(rs, header);
            }
            case "REPLAY" -> {
                StringBuilder w = new StringBuilder(" WHERE 1 = 1 ");
                List<Object> a = new ArrayList<>();
                appendText(w, a, "status", str(b, "status"), false);
                appendScopes(w, a, "owner_id", "warehouse_id");
                List<Map<String, Object>> rs = rows("SELECT * FROM wms_dlq_replay " + w + " ORDER BY id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "messageId", "topic", "replayReason", "status", "replayBy",
                        "replayedAt", "requestId", "resultMsg", "ownerId");
                lines = toLines(rs, header);
            }
            case "ALERT" -> {
                StringBuilder w = new StringBuilder(" WHERE e.deleted = 0 ");
                List<Object> a = new ArrayList<>();
                appendText(w, a, "e.status", str(b, "status"), false);
                appendText(w, a, "e.level", str(b, "level"), false);
                appendScopes(w, a, "0", "COALESCE(r.warehouse_id, 0)");
                List<Map<String, Object>> rs = rows("""
                        SELECT e.*, r.warehouse_id AS rule_warehouse_id
                        FROM wms_alert_event e LEFT JOIN wms_alert_rule r ON r.id = e.rule_id
                        """ + w + " ORDER BY e.id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "eventNo", "ruleType", "title", "level", "status",
                        "ruleWarehouseId", "notifyCount", "firstSeenAt", "lastSeenAt");
                lines = toLines(rs, header);
            }
            case "SILENCE" -> {
                StringBuilder w = new StringBuilder(" WHERE 1 = 1 ");
                List<Object> a = new ArrayList<>();
                appendText(w, a, "status", str(b, "status"), false);
                appendScopes(w, a, "scope_owner_id", "scope_warehouse_id");
                List<Map<String, Object>> rs = rows("SELECT * FROM wms_alert_silence " + w + " ORDER BY id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "alertCode", "scopeWarehouseId", "scopeOwnerId", "silenceFrom",
                        "silenceTo", "reason", "createdBy", "status", "revokedBy");
                lines = toLines(rs, header);
            }
            case "TICKET" -> {
                StringBuilder w = new StringBuilder(" WHERE deleted = 0 AND exception_type = 'OPS_INCIDENT' ");
                List<Object> a = new ArrayList<>();
                appendText(w, a, "status", str(b, "status"), false);
                appendScopes(w, a, "0", "warehouse_id");
                List<Map<String, Object>> rs = rows("SELECT * FROM wms_exception_order " + w + " ORDER BY id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "exceptionNo", "title", "content", "status", "priority",
                        "warehouseId", "requestId", "createTime");
                lines = toLines(rs, header);
            }
            default -> {
                StringBuilder w = new StringBuilder("""
                        WHERE exception_id IN
                          (SELECT id FROM wms_exception_order WHERE exception_type = 'OPS_INCIDENT' AND deleted = 0)
                        """);
                List<Object> a = new ArrayList<>();
                if (lng(b, "ticketId") != null) { w.append(" AND exception_id = ? "); a.add(lng(b, "ticketId")); }
                List<Map<String, Object>> rs = rows("SELECT * FROM wms_exception_log " + w + " ORDER BY id DESC LIMIT " + limit, a.toArray());
                header = List.of("id", "exceptionId", "action", "fromStatus", "toStatus", "operator", "comment", "createTime");
                lines = toLines(rs, header);
            }
        }
        StringBuilder csv = new StringBuilder("\uFEFF").append(csvLine(header.stream().map(Object::toString).toList())).append("\r\n");
        for (List<Object> line : lines) csv.append(csvLine(line)).append("\r\n");
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("kind", kind);
        r.put("fileName", "V62-" + kind.toLowerCase() + "-" + LocalDate.now() + ".csv");
        r.put("header", header);
        r.put("rowCount", lines.size());
        r.put("csv", csv.toString());
        r.put("readonly", true);
        r.put("note", "只读 CSV 导出，不写任何库表或库存数量");
        return r;
    }

    // ==================== 公共工具 ====================

    private List<List<Object>> toLines(List<Map<String, Object>> rs, List<String> header) {
        List<List<Object>> lines = new ArrayList<>();
        for (Map<String, Object> r : rs) {
            List<Object> line = new ArrayList<>();
            for (String h : header) line.add(r.get(h));
            lines.add(line);
        }
        return lines;
    }

    private static String csvLine(List<?> cells) {
        return cells.stream().map(V62ObservabilityService::csvCell).collect(Collectors.joining(","));
    }

    private static String csvCell(Object v) {
        String s = v == null ? "" : String.valueOf(v).replace("\r", " ").replace("\n", " ");
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    private void assertQueryScope(Long wh, Long owner) {
        if (wh != null) warehouseScopeGuard.assertQueryWarehouse(wh);
        if (owner != null) ownerScopeGuard.assertQueryAllowed(owner);
        ownerScopeGuard.allowedOrNull();
        warehouseScopeGuard.allowedOrNull();
    }

    private void assertWriteScope(Long wh, Long owner) {
        if (wh != null && wh != 0) warehouseScopeGuard.assertWriteWarehouse(wh);
        if (owner != null && owner != 0) ownerScopeGuard.assertOwnerAllowed(owner);
        ownerScopeGuard.allowedOrNull();
        warehouseScopeGuard.allowedOrNull();
    }

    private void appendScopes(StringBuilder where, List<Object> args, String ownerCol, String whCol) {
        Set<Long> owners = ownerScopeGuard.allowedOrNull();
        if (owners != null) {
            if (owners.isEmpty()) where.append(" AND 1 = 0 ");
            else if (ownerCol != null) {
                where.append(" AND (").append(ownerCol).append(" = 0 OR ").append(ownerCol).append(" IN (")
                        .append(owners.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
            }
        }
        Set<Long> whs = warehouseScopeGuard.allowedOrNull();
        if (whs != null) {
            if (whs.isEmpty()) where.append(" AND 1 = 0 ");
            else if (whCol != null) {
                where.append(" AND (").append(whCol).append(" = 0 OR ").append(whCol).append(" IN (")
                        .append(whs.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
            }
        }
    }

    private void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        if (!StringUtils.hasText(v)) return;
        where.append(" AND ").append(col);
        if (like) { where.append(" LIKE ? "); args.add("%" + v.trim() + "%"); }
        else { where.append(" = ? "); args.add(v.trim()); }
    }

    private <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay = idempotentService.beginOrReplay(requestId.trim(), action, "");
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>(replay);
            out.put("replayed", true);
            @SuppressWarnings("unchecked")
            T r = (T) out;
            return r;
        }
        try {
            Map<String, Object> result = body.get();
            idempotentService.finish(requestId.trim(), result);
            @SuppressWarnings("unchecked")
            T r = (T) result;
            return r;
        } catch (RuntimeException e) {
            try {
                jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", requestId.trim());
            } catch (RuntimeException ignored) {
                // 清理失败不掩盖业务异常
            }
            throw e;
        }
    }

    private static String requireRequestId(Map<String, Object> b) {
        String v = str(b, "requestId");
        if (v == null) throw new BusinessException(BizCode.BIZ_FAIL, "requestId 必填");
        return v;
    }

    private static String requireStr(Map<String, Object> b, String key) {
        String v = str(b, key);
        if (v == null) throw new BusinessException(BizCode.BIZ_FAIL, key + " 必填");
        return v;
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static Integer intOf(Map<String, Object> b, String key) {
        Long v = lng(b, key);
        return v == null ? null : v.intValue();
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
    }

    private static double round2(double v) {
        return BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP).doubleValue();
    }

    private static int p95(List<Integer> sorted) {
        if (sorted == null || sorted.isEmpty()) return 0;
        List<Integer> list = sorted.stream().sorted().toList();
        int idx = (int) Math.ceil(list.size() * 0.95) - 1;
        return list.get(Math.max(0, Math.min(list.size() - 1, idx)));
    }

    private static String normalizeTime(String s, boolean endOfDay) {
        String v = s.trim().replace('T', ' ');
        try {
            return LocalDateTime.parse(v, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")).format(TS_FMT);
        } catch (Exception ignored) { /* 尝试其它格式 */ }
        try {
            return LocalDateTime.parse(v, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")).format(TS_FMT);
        } catch (Exception ignored) { /* 尝试日期格式 */ }
        try {
            return LocalDate.parse(v).atTime(endOfDay ? 23 : 0, endOfDay ? 59 : 0, endOfDay ? 59 : 0).format(TS_FMT);
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "时间格式错误，应为 yyyy-MM-dd HH:mm:ss：" + s);
        }
    }

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private Integer queryInt(String sql, Object... args) {
        List<Integer> list = jdbcTemplate.queryForList(sql, Integer.class, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private int update(String sql, Object... args) {
        return jdbcTemplate.update(sql, args);
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = rows(sql, args);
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
                if (val instanceof BigDecimal bd) val = plain(bd);
                else if (val != null && ("id".equals(key) || key.endsWith("Id"))) val = String.valueOf(val);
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
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1
                : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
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
