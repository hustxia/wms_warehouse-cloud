package com.wms_warehouse.service;

import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * V7.1 F-05：履约看板 —— 按仓库 / 波次 / 拣货员统计待拣、在拣、短拣单数、补拣完成率、超时率。
 *
 * <p>只读端点：无任何写库动作（不落快照、不改状态、不碰库存），统计窗口按
 * {@code wms_pick_task / wms_repick_task / wms_outbound_sla} 的 create_time 起算。
 * <p>口径：待拣 = PENDING；在拣 = ASSIGNED/DOING；短拣单数 = 窗口内登记的补拣任务数（不含已取消）；
 * 补拣完成率 = DONE / (补拣总数 - 已取消)；超时率 = SLA 已超时数 / SLA 总数。
 */
@Service
public class V71FulfillmentBoardService {

    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;

    public Map<String, Object> board(Map<String, Object> body) {
        int days = intOrDefault(body, "days", 7);
        if (days < 1 || days > 90) {
            throw new BusinessException(BizCode.BIZ_FAIL, "days 必须为 1~90");
        }
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        }
        if (ownerId != null) {
            ownerScopeGuard.assertQueryAllowed(ownerId);
        }

        // ---- 拣货任务（待拣/在拣/已拣）按仓库 ----
        List<Object> pickArgs = new ArrayList<>();
        pickArgs.add(Timestamp.valueOf(since));
        StringBuilder pickWh = new StringBuilder(" AND t.deleted = 0 AND t.create_time >= ? ");
        appendScope(pickWh, pickArgs, "o.warehouse_id", "t.owner_id", warehouseId, ownerId);
        List<Map<String, Object>> pickByWh = rows("SELECT o.warehouse_id AS warehouse_id, "
                + "SUM(CASE WHEN t.status = 'PENDING' THEN 1 ELSE 0 END) AS pending_cnt, "
                + "SUM(CASE WHEN t.status IN ('ASSIGNED', 'DOING') THEN 1 ELSE 0 END) AS picking_cnt, "
                + "SUM(CASE WHEN t.status = 'DONE' THEN 1 ELSE 0 END) AS done_cnt, "
                + "COUNT(*) AS task_cnt "
                + "FROM wms_pick_task t JOIN wms_outbound_order o ON o.id = t.order_id AND o.deleted = 0 "
                + "WHERE 1 = 1" + pickWh + " GROUP BY o.warehouse_id", pickArgs.toArray());

        // ---- 补拣任务（短拣单数/补拣完成率）按仓库 ----
        List<Object> repickArgs = new ArrayList<>();
        repickArgs.add(Timestamp.valueOf(since));
        StringBuilder repickWh = new StringBuilder(" AND r.deleted = 0 AND r.create_time >= ? ");
        appendScope(repickWh, repickArgs, "r.warehouse_id", "r.owner_id", warehouseId, ownerId);
        List<Map<String, Object>> repickByWh = rows("SELECT r.warehouse_id AS warehouse_id, "
                + "SUM(CASE WHEN r.status <> 'CANCELLED' THEN 1 ELSE 0 END) AS short_cnt, "
                + "SUM(CASE WHEN r.status = 'DONE' THEN 1 ELSE 0 END) AS repick_done, "
                + "SUM(CASE WHEN r.status = 'CREATED' THEN 1 ELSE 0 END) AS repick_pending, "
                + "SUM(CASE WHEN r.status = 'ASSIGNED' THEN 1 ELSE 0 END) AS repick_doing, "
                + "SUM(CASE WHEN r.status = 'CANCELLED' THEN 1 ELSE 0 END) AS repick_cancelled, "
                + "COUNT(*) AS repick_cnt, COALESCE(SUM(r.short_qty), 0) AS short_qty "
                + "FROM wms_repick_task r WHERE 1 = 1" + repickWh + " GROUP BY r.warehouse_id",
                repickArgs.toArray());

        // ---- 承诺时效（超时率）按仓库 ----
        List<Object> slaArgs = new ArrayList<>();
        slaArgs.add(Timestamp.valueOf(since));
        StringBuilder slaWh = new StringBuilder(" AND s.deleted = 0 AND s.create_time >= ? ");
        appendScope(slaWh, slaArgs, "s.warehouse_id", "s.owner_id", warehouseId, ownerId);
        List<Map<String, Object>> slaByWh = rows("SELECT s.warehouse_id AS warehouse_id, COUNT(*) AS sla_cnt, "
                + "SUM(CASE WHEN s.status = 'BREACHED' THEN 1 ELSE 0 END) AS breach_cnt, "
                + "SUM(CASE WHEN s.status = 'AT_RISK' THEN 1 ELSE 0 END) AS at_risk_cnt "
                + "FROM wms_outbound_sla s WHERE 1 = 1" + slaWh + " GROUP BY s.warehouse_id", slaArgs.toArray());

        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (Map<String, Object> r : pickByWh) {
            Map<String, Object> row = merged.computeIfAbsent(key(r.get("warehouseId")), this::newRow);
            row.put("pending", num(r.get("pendingCnt")));
            row.put("picking", num(r.get("pickingCnt")));
            row.put("pickedDone", num(r.get("doneCnt")));
            row.put("taskCount", num(r.get("taskCnt")));
        }
        for (Map<String, Object> r : repickByWh) {
            Map<String, Object> row = merged.computeIfAbsent(key(r.get("warehouseId")), this::newRow);
            row.put("shortCount", num(r.get("shortCnt")));
            row.put("repickDone", num(r.get("repickDone")));
            row.put("repickPending", num(r.get("repickPending")));
            row.put("repickDoing", num(r.get("repickDoing")));
            row.put("repickCancelled", num(r.get("repickCancelled")));
            row.put("repickCount", num(r.get("repickCnt")));
            row.put("shortQty", dec(r.get("shortQty")));
        }
        for (Map<String, Object> r : slaByWh) {
            Map<String, Object> row = merged.computeIfAbsent(key(r.get("warehouseId")), this::newRow);
            row.put("slaCount", num(r.get("slaCnt")));
            row.put("slaBreached", num(r.get("breachCnt")));
            row.put("slaAtRisk", num(r.get("atRiskCnt")));
        }
        List<Map<String, Object>> byWarehouse = new ArrayList<>();
        for (Map<String, Object> row : merged.values()) {
            fillRates(row);
            byWarehouse.add(row);
        }

        // ---- 按波次 ----
        List<Object> waveArgs = new ArrayList<>();
        waveArgs.add(Timestamp.valueOf(since));
        StringBuilder waveWh = new StringBuilder(" AND t.deleted = 0 AND t.create_time >= ? AND t.wave_no IS NOT NULL ");
        appendScope(waveWh, waveArgs, "o.warehouse_id", "t.owner_id", warehouseId, ownerId);
        List<Map<String, Object>> byWave = rows("SELECT t.wave_no, "
                + "SUM(CASE WHEN t.status = 'PENDING' THEN 1 ELSE 0 END) AS pending_cnt, "
                + "SUM(CASE WHEN t.status IN ('ASSIGNED', 'DOING') THEN 1 ELSE 0 END) AS picking_cnt, "
                + "SUM(CASE WHEN t.status = 'DONE' THEN 1 ELSE 0 END) AS done_cnt, COUNT(*) AS task_cnt "
                + "FROM wms_pick_task t JOIN wms_outbound_order o ON o.id = t.order_id AND o.deleted = 0 "
                + "WHERE 1 = 1" + waveWh + " GROUP BY t.wave_no ORDER BY task_cnt DESC, t.wave_no ASC LIMIT 50",
                waveArgs.toArray());

        // ---- 按拣货员 ----
        List<Object> pickerArgs = new ArrayList<>();
        pickerArgs.add(Timestamp.valueOf(since));
        StringBuilder pickerWh = new StringBuilder(
                " AND t.deleted = 0 AND t.create_time >= ? AND t.assignee_id IS NOT NULL ");
        appendScope(pickerWh, pickerArgs, "o.warehouse_id", "t.owner_id", warehouseId, ownerId);
        List<Map<String, Object>> byPicker = rows("SELECT t.assignee_id, u.username AS assignee_name, "
                + "SUM(CASE WHEN t.status = 'PENDING' THEN 1 ELSE 0 END) AS pending_cnt, "
                + "SUM(CASE WHEN t.status IN ('ASSIGNED', 'DOING') THEN 1 ELSE 0 END) AS picking_cnt, "
                + "SUM(CASE WHEN t.status = 'DONE' THEN 1 ELSE 0 END) AS done_cnt, COUNT(*) AS task_cnt, "
                + "COALESCE(SUM(t.picked_qty), 0) AS picked_qty "
                + "FROM wms_pick_task t JOIN wms_outbound_order o ON o.id = t.order_id AND o.deleted = 0 "
                + "LEFT JOIN sys_user u ON u.id = t.assignee_id "
                + "WHERE 1 = 1" + pickerWh + " GROUP BY t.assignee_id, u.username "
                + "ORDER BY task_cnt DESC LIMIT 50", pickerArgs.toArray());

        Map<String, Object> kpi = new LinkedHashMap<>();
        int pending = 0;
        int picking = 0;
        int shortCount = 0;
        int repickDone = 0;
        BigDecimal repickAll = BigDecimal.ZERO;
        int slaCount = 0;
        int slaBreached = 0;
        int slaAtRisk = 0;
        for (Map<String, Object> row : byWarehouse) {
            pending += num(row.get("pending"));
            picking += num(row.get("picking"));
            shortCount += num(row.get("shortCount"));
            repickDone += num(row.get("repickDone"));
            repickAll = repickAll.add(bd(row.get("repickAllForRate")));
            slaCount += num(row.get("slaCount"));
            slaBreached += num(row.get("slaBreached"));
            slaAtRisk += num(row.get("slaAtRisk"));
        }
        kpi.put("pendingCount", pending);
        kpi.put("pickingCount", picking);
        kpi.put("shortCount", shortCount);
        kpi.put("repickDone", repickDone);
        kpi.put("repickDoneRate", rate(bd(repickDone), repickAll));
        kpi.put("slaCount", slaCount);
        kpi.put("slaBreached", slaBreached);
        kpi.put("slaBreachRate", rate(bd(slaBreached), bd(slaCount)));
        kpi.put("slaAtRisk", slaAtRisk);
        kpi.put("atRiskRate", rate(bd(slaAtRisk), bd(slaCount)));

        Map<String, Object> caliber = new LinkedHashMap<>();
        caliber.put("pending", "待拣 = 拣货任务 PENDING");
        caliber.put("picking", "在拣 = 拣货任务 ASSIGNED/DOING");
        caliber.put("shortCount", "短拣单数 = 窗口内登记且未取消的补拣任务数");
        caliber.put("repickDoneRate", "补拣完成率 = DONE / (补拣总数 - 已取消)");
        caliber.put("slaBreachRate", "超时率 = SLA BREACHED / SLA 总数");

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", "V7.1");
        out.put("generatedAt", LocalDateTime.now().format(TS_FMT));
        out.put("windowStart", since.format(TS_FMT));
        out.put("windowDays", days);
        out.put("warehouseId", warehouseId == null ? null : String.valueOf(warehouseId));
        out.put("ownerId", ownerId == null ? null : String.valueOf(ownerId));
        out.put("kpi", kpi);
        out.put("byWarehouse", byWarehouse);
        out.put("byWave", normalizeList(byWave, List.of("pendingCnt", "pickingCnt", "doneCnt", "taskCnt")));
        out.put("byPicker", normalizeList(byPicker,
                List.of("pendingCnt", "pickingCnt", "doneCnt", "taskCnt", "pickedQty")));
        out.put("noInventoryWrite", true);
        out.put("caliber", caliber);
        return out;
    }

    // ==================== 内部工具 ====================

    /**
     * 仓库/货主范围收窄：显式传了就校验（越权 403），没传按授权集合 IN 收窄（空集直接 1=0，fail-closed）。
     */
    private void appendScope(StringBuilder sql, List<Object> args, String whCol, String owCol,
                             Long warehouseId, Long ownerId) {
        if (warehouseId != null) {
            sql.append(" AND ").append(whCol).append(" = ? ");
            args.add(warehouseId);
        } else {
            Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) {
                    sql.append(" AND 1 = 0 ");
                } else {
                    sql.append(" AND ").append(whCol).append(" IN (")
                            .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
        if (ownerId != null) {
            sql.append(" AND ").append(owCol).append(" = ? ");
            args.add(ownerId);
        } else {
            Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
            if (allowedOwners != null) {
                if (allowedOwners.isEmpty()) {
                    sql.append(" AND 1 = 0 ");
                } else {
                    sql.append(" AND ").append(owCol).append(" IN (")
                            .append(allowedOwners.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
    }

    private Map<String, Object> newRow(String warehouseId) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("warehouseId", warehouseId);
        row.put("pending", 0);
        row.put("picking", 0);
        row.put("pickedDone", 0);
        row.put("taskCount", 0);
        row.put("shortCount", 0);
        row.put("repickDone", 0);
        row.put("repickPending", 0);
        row.put("repickDoing", 0);
        row.put("repickCancelled", 0);
        row.put("repickCount", 0);
        row.put("shortQty", "0");
        row.put("slaCount", 0);
        row.put("slaBreached", 0);
        row.put("slaAtRisk", 0);
        return row;
    }

    private void fillRates(Map<String, Object> row) {
        BigDecimal repickAll = bd(row.get("repickCount")).subtract(bd(row.get("repickCancelled")));
        if (repickAll.compareTo(BigDecimal.ZERO) < 0) {
            repickAll = BigDecimal.ZERO;
        }
        row.put("repickAllForRate", repickAll.toPlainString());
        row.put("repickDoneRate", rate(bd(row.get("repickDone")), repickAll));
        row.put("slaBreachRate", rate(bd(row.get("slaBreached")), bd(row.get("slaCount"))));
        row.put("atRiskRate", rate(bd(row.get("slaAtRisk")), bd(row.get("slaCount"))));
    }

    private List<Map<String, Object>> normalizeList(List<Map<String, Object>> list, List<String> numericKeys) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : list) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                Object v = e.getValue();
                if (numericKeys.contains(e.getKey())) {
                    v = num(v);
                } else if (v instanceof BigDecimal d) {
                    v = d.stripTrailingZeros().toPlainString();
                }
                row.put(e.getKey(), v);
            }
            out.add(row);
        }
        return out;
    }

    private static String rate(BigDecimal numerator, BigDecimal denominator) {
        if (denominator == null || denominator.compareTo(BigDecimal.ZERO) == 0) {
            return "0.0000";
        }
        return numerator.divide(denominator, 4, RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal bd(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v instanceof BigDecimal d) {
            return d;
        }
        return new BigDecimal(String.valueOf(v));
    }

    private static int num(Object v) {
        return bd(v).intValue();
    }

    private static String dec(Object v) {
        return bd(v).stripTrailingZeros().toPlainString();
    }

    private static String key(Object v) {
        return v == null ? "0" : String.valueOf(v);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (Map<String, Object> raw : jdbcTemplate.queryForList(sql, args)) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : raw.entrySet()) {
                String k = camel(e.getKey());
                Object v = e.getValue();
                if (v instanceof Timestamp t) {
                    v = t.toLocalDateTime().format(TS_FMT);
                } else if (v instanceof java.sql.Date d) {
                    v = d.toLocalDate().format(DATE_FMT);
                } else if (v != null && ("id".equals(k) || k.endsWith("Id"))) {
                    v = String.valueOf(v);
                }
                row.put(k, v);
            }
            list.add(row);
        }
        return list;
    }

    private static String camel(String s) {
        if (s == null) {
            return null;
        }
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

    private static int intOrDefault(Map<String, Object> b, String key, int def) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return def;
        }
        return Integer.parseInt(String.valueOf(v).trim());
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return null;
        }
        return Long.valueOf(String.valueOf(v).trim());
    }
}
