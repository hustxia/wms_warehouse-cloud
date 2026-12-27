package com.wms_warehouse.pda.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-11/F-12：PDA 侧只读报表（人员绩效、拣货效率）与 PDA 看板聚合。
 *
 * <p>只读主库表（wms_task_pool / wms_pick_task / wms_wave / wms_exception_order / wms_alert_event），
 * 不触碰库存域表与任何写入口。
 */
@Service
public class PdaReportService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 人员绩效：任务数/完成数/完成率/平均完成时长/异常差错数（差错来自异常单责任人）。 */
    public Map<String, Object> performance(Long warehouseId) {
        List<Map<String, Object>> raw = jdbcTemplate.queryForList(
                "SELECT assignee AS username, COUNT(*) AS taskCount, "
                        + "COALESCE(SUM(CASE WHEN status='DONE' THEN 1 ELSE 0 END),0) AS doneCount, "
                        + "COALESCE(SUM(CASE WHEN status IN ('ASSIGNED','DOING') THEN 1 ELSE 0 END),0) AS doingCount, "
                        + "COALESCE(SUM(CASE WHEN status='POOL' THEN 1 ELSE 0 END),0) AS poolCount, "
                        + "COALESCE(SUM(task_qty),0) AS totalQty, "
                        + "COALESCE(ROUND(AVG(CASE WHEN status='DONE' AND claimed_at IS NOT NULL AND finished_at IS NOT NULL "
                        + "THEN TIMESTAMPDIFF(MINUTE, claimed_at, finished_at) END),1),0) AS avgFinishMinutes "
                        + "FROM wms_task_pool WHERE deleted=0 AND assignee IS NOT NULL "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY assignee ORDER BY doneCount DESC, username",
                warehouseId, warehouseId);
        List<Map<String, Object>> rows = new ArrayList<>();
        int totalTasks = 0;
        int totalDone = 0;
        for (Map<String, Object> r : raw) {
            int taskCount = intOf(r.get("taskCount"));
            int doneCount = intOf(r.get("doneCount"));
            String username = String.valueOf(r.get("username"));
            Integer errors = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_exception_order WHERE deleted=0 AND responsible=? AND status<>'CLOSED'",
                    Integer.class, username);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("username", username);
            row.put("taskCount", taskCount);
            row.put("doneCount", doneCount);
            row.put("doingCount", intOf(r.get("doingCount")));
            row.put("poolCount", intOf(r.get("poolCount")));
            row.put("completionRate", taskCount > 0
                    ? BigDecimal.valueOf(doneCount).divide(BigDecimal.valueOf(taskCount), 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO);
            row.put("totalQty", dec(r.get("totalQty")));
            row.put("avgFinishMinutes", dec(r.get("avgFinishMinutes")));
            row.put("errorCount", errors == null ? 0 : errors);
            rows.add(row);
            totalTasks += taskCount;
            totalDone += doneCount;
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("personCount", rows.size());
        summary.put("totalTasks", totalTasks);
        summary.put("totalDone", totalDone);
        summary.put("completionRate", totalTasks > 0
                ? BigDecimal.valueOf(totalDone).divide(BigDecimal.valueOf(totalTasks), 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_task_pool（deleted=0，assignee 非空）按作业员汇总；完成率=DONE/总任务；"
                + "平均完成时长=AVG(finished_at-claimed_at) 分钟；差错数=该员为责任人的未关闭异常单数");
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 拣货效率：近 N 天按日汇总任务数/拣货量/完成率/平均拣货分钟/每小时拣货量。 */
    public Map<String, Object> pickEfficiency(Long warehouseId, Integer days) {
        int d = days == null || days < 1 ? 7 : Math.min(days, 90);
        List<Map<String, Object>> raw = jdbcTemplate.queryForList(
                "SELECT DATE(t.created_at) AS statDate, COUNT(*) AS taskCount, "
                        + "COALESCE(SUM(CASE WHEN t.status='DONE' THEN 1 ELSE 0 END),0) AS doneCount, "
                        + "COALESCE(SUM(t.task_qty),0) AS taskQty, COALESCE(SUM(t.picked_qty),0) AS pickedQty, "
                        + "COALESCE(ROUND(AVG(CASE WHEN t.status='DONE' AND t.finished_at IS NOT NULL "
                        + "THEN TIMESTAMPDIFF(MINUTE, t.created_at, t.finished_at) END),1),0) AS avgPickMinutes, "
                        + "COALESCE(ROUND(SUM(CASE WHEN t.status='DONE' AND t.finished_at IS NOT NULL "
                        + "THEN TIMESTAMPDIFF(SECOND, t.created_at, t.finished_at) ELSE 0 END)/3600,2),0) AS totalHours "
                        + "FROM wms_pick_task t LEFT JOIN wms_outbound_order o ON o.id = t.order_id AND o.deleted=0 "
                        + "WHERE t.deleted=0 AND t.created_at >= DATE_SUB(CURDATE(), INTERVAL ? DAY) "
                        + "AND (? IS NULL OR o.warehouse_id=?) GROUP BY DATE(t.created_at) ORDER BY statDate DESC",
                d, warehouseId, warehouseId);
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalTaskQty = BigDecimal.ZERO;
        BigDecimal totalPickedQty = BigDecimal.ZERO;
        int totalTasks = 0;
        int totalDone = 0;
        BigDecimal totalHours = BigDecimal.ZERO;
        for (Map<String, Object> r : raw) {
            int taskCount = intOf(r.get("taskCount"));
            int doneCount = intOf(r.get("doneCount"));
            BigDecimal pickedQty = dec(r.get("pickedQty"));
            BigDecimal hours = dec(r.get("totalHours"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("statDate", String.valueOf(r.get("statDate")));
            row.put("taskCount", taskCount);
            row.put("doneCount", doneCount);
            row.put("taskQty", dec(r.get("taskQty")));
            row.put("pickedQty", pickedQty);
            row.put("pickRate", taskCount > 0
                    ? BigDecimal.valueOf(doneCount).divide(BigDecimal.valueOf(taskCount), 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO);
            row.put("avgPickMinutes", dec(r.get("avgPickMinutes")));
            row.put("qtyPerHour", hours.signum() > 0
                    ? pickedQty.divide(hours, 2, RoundingMode.HALF_UP) : BigDecimal.ZERO);
            rows.add(row);
            totalTaskQty = totalTaskQty.add(dec(r.get("taskQty")));
            totalPickedQty = totalPickedQty.add(pickedQty);
            totalTasks += taskCount;
            totalDone += doneCount;
            totalHours = totalHours.add(hours);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("days", d);
        summary.put("totalTasks", totalTasks);
        summary.put("totalDone", totalDone);
        summary.put("totalTaskQty", totalTaskQty);
        summary.put("totalPickedQty", totalPickedQty);
        summary.put("totalHours", totalHours);
        summary.put("qtyPerHour", totalHours.signum() > 0
                ? totalPickedQty.divide(totalHours, 2, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_pick_task（deleted=0）左连 wms_outbound_order 按日汇总；"
                + "每小时拣货量=pickedQty/SUM(完成任务的 finished_at-created_at 小时)");
        out.put("days", d);
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** PDA 看板：任务池状态分布、拣货任务与波次进度。 */
    public Map<String, Object> dashboardTasks(Long warehouseId) {
        List<Map<String, Object>> statusRows = new ArrayList<>();
        int total = 0;
        int done = 0;
        int pool = 0;
        int doing = 0;
        int doingAndPool = 0;
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM wms_task_pool WHERE deleted=0 "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY status ORDER BY cnt DESC",
                warehouseId, warehouseId)) {
            String status = String.valueOf(r.get("status"));
            int cnt = intOf(r.get("cnt"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("status", status);
            row.put("count", cnt);
            statusRows.add(row);
            total += cnt;
            if ("DONE".equals(status)) done += cnt;
            if ("POOL".equals(status)) pool += cnt;
            if ("ASSIGNED".equals(status) || "DOING".equals(status)) doing += cnt;
        }
        doingAndPool = pool + doing;
        Integer waveTotal = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_wave WHERE deleted=0 AND (? IS NULL OR warehouse_id=?)",
                Integer.class, warehouseId, warehouseId);
        Integer waveDone = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_wave WHERE deleted=0 AND status='DONE' AND (? IS NULL OR warehouse_id=?)",
                Integer.class, warehouseId, warehouseId);
        Integer pickTotal = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_pick_task WHERE deleted=0", Integer.class);
        Integer pickDone = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_pick_task WHERE deleted=0 AND status='DONE'", Integer.class);
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("taskTotal", total);
        summary.put("taskDone", done);
        summary.put("taskCompletionRate", total > 0
                ? BigDecimal.valueOf(done).divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("poolCount", pool);
        summary.put("doingCount", doing);
        summary.put("pendingDispatchCount", doingAndPool);
        summary.put("waveTotal", waveTotal == null ? 0 : waveTotal);
        summary.put("waveDone", waveDone == null ? 0 : waveDone);
        summary.put("pickTotal", pickTotal == null ? 0 : pickTotal);
        summary.put("pickDone", pickDone == null ? 0 : pickDone);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_task_pool 按 status 计数；波次/拣货任务直接计数（deleted=0）");
        out.put("summary", summary);
        out.put("rows", statusRows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** PDA 看板：未关闭异常、未处理预警与未读站内通知。 */
    public Map<String, Object> dashboardExceptionAlert(Long warehouseId) {
        int exTotal = count("SELECT COUNT(*) FROM wms_exception_order WHERE deleted=0 AND (? IS NULL OR warehouse_id=?)",
                warehouseId, warehouseId);
        int exOpen = count("SELECT COUNT(*) FROM wms_exception_order WHERE deleted=0 AND status='OPEN' "
                + "AND (? IS NULL OR warehouse_id=?)", warehouseId, warehouseId);
        int exClosed = count("SELECT COUNT(*) FROM wms_exception_order WHERE deleted=0 AND status='CLOSED' "
                + "AND (? IS NULL OR warehouse_id=?)", warehouseId, warehouseId);
        int alertTotal = count("SELECT COUNT(*) FROM wms_alert_event WHERE deleted=0");
        int alertOpen = count("SELECT COUNT(*) FROM wms_alert_event WHERE deleted=0 AND status='OPEN'");
        int unread = count("SELECT COUNT(*) FROM wms_notify_message WHERE deleted=0 AND read_flag=0");
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT exception_type, COUNT(*) AS total, "
                        + "COALESCE(SUM(CASE WHEN status<>'CLOSED' THEN 1 ELSE 0 END),0) AS open_count "
                        + "FROM wms_exception_order WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) "
                        + "GROUP BY exception_type ORDER BY open_count DESC, total DESC", warehouseId, warehouseId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("exceptionType", r.get("exception_type"));
            row.put("total", intOf(r.get("total")));
            row.put("openCount", intOf(r.get("open_count")));
            rows.add(row);
        }
        List<Map<String, Object>> alerts = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT id, event_no, rule_type, level, title, status, last_seen_at FROM wms_alert_event "
                        + "WHERE deleted=0 ORDER BY id DESC LIMIT 10")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", String.valueOf(r.get("id")));
            row.put("eventNo", r.get("event_no"));
            row.put("ruleType", r.get("rule_type"));
            row.put("level", r.get("level"));
            row.put("title", r.get("title"));
            row.put("status", r.get("status"));
            row.put("lastSeenAt", r.get("last_seen_at") == null ? null : String.valueOf(r.get("last_seen_at")));
            alerts.add(row);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("exceptionTotal", exTotal);
        summary.put("openExceptions", exOpen);
        summary.put("handlingExceptions", exTotal - exOpen - exClosed);
        summary.put("closedExceptions", exClosed);
        summary.put("alertTotal", alertTotal);
        summary.put("openAlerts", alertOpen);
        summary.put("unreadNotifies", unread);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "未关闭异常=status<>'CLOSED'；未处理预警=wms_alert_event.status='OPEN'；未读通知=wms_notify_message.read_flag=0");
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("alerts", alerts);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private static BigDecimal dec(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal b) return b;
        return new BigDecimal(String.valueOf(o));
    }

    private static int intOf(Object o) {
        return o == null ? 0 : ((Number) o).intValue();
    }
}
