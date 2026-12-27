package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.client.NotifyClient;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-09：预警规则 CRUD、手动扫描（定时默认关）、事件去重与站内通知投递。
 *
 * <p>单规则失败只记录 error，不影响其他规则；同规则+同业务键在未恢复期间只产生一条事件与一次通知。
 */
@Service
public class V32AlertService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private V32InvQuery invQuery;

    @Autowired
    private NotifyClient notifyClient;

    public Map<String, Object> rulePage(Integer pageNum, Integer pageSize, String ruleType, Integer enabled) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (ruleType != null && !ruleType.isBlank()) { where.append(" AND rule_type=? "); args.add(ruleType.trim()); }
        if (enabled != null) { where.append(" AND enabled=? "); args.add(enabled); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_alert_rule" + where,
                Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT * FROM wms_alert_rule" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageOut(records, total);
    }

    public Map<String, Object> ruleSave(Map<String, Object> body, boolean create) {
        String code = requireStr(body, "ruleCode");
        String name = requireStr(body, "ruleName");
        String type = requireStr(body, "ruleType");
        if (!List.of("OUT_OF_STOCK", "OVER_STOCK", "TASK_TIMEOUT", "EXPIRY").contains(type)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "不支持的预警类型：" + type);
        }
        BigDecimal threshold = new BigDecimal(String.valueOf(body.get("threshold")));
        String users = str(body.get("notifyUsers"));
        if (users == null || users.isBlank()) users = "admin";
        int enabled = body.get("enabled") == null ? 1 : Integer.valueOf(String.valueOf(body.get("enabled")));
        Long id = num(body.get("id"));
        if (create) {
            id = IdWorker.getId();
            jdbcTemplate.update(
                    "INSERT INTO wms_alert_rule (id, rule_code, rule_name, rule_type, warehouse_id, sku_id, "
                            + "threshold, notify_users, enabled, remark, create_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, code, name, type, num(body.get("warehouseId")), num(body.get("skuId")),
                    threshold, users, enabled, str(body.get("remark")), operator());
            return Map.of("id", String.valueOf(id), "ruleCode", code);
        }
        if (id == null) throw new BusinessException(BizCode.FIELD_READONLY, "修改规则需传 id");
        int n = jdbcTemplate.update(
                "UPDATE wms_alert_rule SET rule_name=?, rule_type=?, warehouse_id=?, sku_id=?, threshold=?, "
                        + "notify_users=?, enabled=?, remark=?, update_by=? WHERE id=? AND deleted=0",
                name, type, num(body.get("warehouseId")), num(body.get("skuId")), threshold, users,
                enabled, str(body.get("remark")), operator(), id);
        if (n != 1) throw new BusinessException(BizCode.NOT_FOUND, "预警规则不存在：" + id);
        return Map.of("id", String.valueOf(id), "updated", n);
    }

    public Map<String, Object> ruleDelete(Long id) {
        int n = jdbcTemplate.update("UPDATE wms_alert_rule SET enabled=0, deleted=1, update_by=? WHERE id=? AND deleted=0",
                operator(), id);
        return Map.of("deleted", n);
    }

    /** 手动扫描；定时扫描默认关闭，由配置开关控制，避免无人值守刷屏 */
    public Map<String, Object> scan() {
        List<Map<String, Object>> rules = jdbcTemplate.queryForList(
                "SELECT * FROM wms_alert_rule WHERE deleted=0 AND enabled=1 ORDER BY id");
        List<Map<String, Object>> results = new ArrayList<>();
        int totalHits = 0;
        for (Map<String, Object> rule : rules) {
            String ruleCode = str(rule.get("rule_code"));
            String ruleType = str(rule.get("rule_type"));
            Long ruleId = ((Number) rule.get("id")).longValue();
            BigDecimal threshold = new BigDecimal(String.valueOf(rule.get("threshold")));
            Long warehouseId = num(rule.get("warehouse_id"));
            Long skuId = num(rule.get("sku_id"));
            String users = str(rule.get("notify_users"));
            int hits = 0;
            try {
                List<Map<String, Object>> rows = matches(ruleType, warehouseId, skuId, threshold);
                for (Map<String, Object> row : rows) {
                    String bizKey = bizKeyOf(ruleType, row);
                    String dedup = ruleId + ":" + bizKey;
                    List<Map<String, Object>> exists = jdbcTemplate.queryForList(
                            "SELECT id, status FROM wms_alert_event WHERE dedup_key=? LIMIT 1", dedup);
                    Long eventId;
                    if (!exists.isEmpty()) {
                        Map<String, Object> old = exists.get(0);
                        if (!"CLOSED".equals(str(old.get("status")))) continue;
                        eventId = ((Number) old.get("id")).longValue();
                        jdbcTemplate.update(
                                "UPDATE wms_alert_event SET status='OPEN', last_seen_at=NOW(), notify_count=notify_count+1 "
                                        + "WHERE id=?", eventId);
                    } else {
                        eventId = IdWorker.getId();
                        String no = "AE-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                                + "-" + String.format("%04d", Math.abs(eventId % 10000));
                        jdbcTemplate.update(
                                "INSERT INTO wms_alert_event (id, event_no, rule_id, rule_type, biz_key, dedup_key, "
                                        + "title, content, level, status, notify_count) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', 1)",
                                eventId, no, ruleId, ruleType, bizKey, dedup,
                                str(rule.get("rule_name")), describe(ruleType, row, threshold),
                                "OUT_OF_STOCK".equals(ruleType) ? "CRITICAL" : "WARN");
                    }
                    notifyClient.sendAlert(str(rule.get("rule_name")), describe(ruleType, row, threshold), users, eventId);
                    hits++;
                }
            } catch (Exception e) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("ruleCode", ruleCode);
                err.put("hits", hits);
                err.put("error", e.getMessage());
                results.add(err);
                continue;
            }
            Map<String, Object> ok = new LinkedHashMap<>();
            ok.put("ruleCode", ruleCode);
            ok.put("hits", hits);
            results.add(ok);
            totalHits += hits;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("results", results);
        out.put("totalHits", totalHits);
        return out;
    }

    public Map<String, Object> eventPage(Integer pageNum, Integer pageSize, String status, String ruleType) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND status=? "); args.add(status.trim()); }
        if (ruleType != null && !ruleType.isBlank()) { where.append(" AND rule_type=? "); args.add(ruleType.trim()); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_alert_event" + where,
                Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT * FROM wms_alert_event" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        return pageOut(records, total);
    }

    public Map<String, Object> eventAction(Long id, String action) {
        String target = "ack".equalsIgnoreCase(action) ? "ACK" : "CLOSED";
        int n = jdbcTemplate.update(
                "UPDATE wms_alert_event SET status=?, last_seen_at=NOW(), update_by=? WHERE id=? AND deleted=0",
                target, operator(), id);
        if (n != 1) throw new BusinessException(BizCode.NOT_FOUND, "预警事件不存在：" + id);
        return Map.of("id", String.valueOf(id), "status", target);
    }

    private List<Map<String, Object>> matches(String ruleType, Long wh, Long sku, BigDecimal threshold) {
        if ("TASK_TIMEOUT".equals(ruleType)) {
            return jdbcTemplate.queryForList(
                    "SELECT id, task_no FROM wms_task_pool WHERE deleted=0 AND status IN ('POOL','ASSIGNED','DOING') "
                            + "AND (? IS NULL OR warehouse_id=?) AND create_time < DATE_SUB(NOW(), INTERVAL ? MINUTE) LIMIT 100",
                    wh, wh, threshold.intValue());
        }
        return invQuery.alertRows(ruleType, wh, sku, threshold);
    }

    private static String bizKeyOf(String ruleType, Map<String, Object> row) {
        if ("TASK_TIMEOUT".equals(ruleType)) return String.valueOf(row.get("id"));
        return row.get("sku_id") + ":" + row.get("warehouse_id");
    }

    private static String describe(String ruleType, Map<String, Object> row, BigDecimal threshold) {
        String v = row.get("value") == null ? "" : String.valueOf(row.get("value"));
        return switch (ruleType) {
            case "OUT_OF_STOCK" -> "SKU " + row.get("sku_id") + " 可用量 " + v + " 低于阈值 " + threshold;
            case "OVER_STOCK" -> "SKU " + row.get("sku_id") + " 在库 " + v + " 超过阈值 " + threshold;
            case "TASK_TIMEOUT" -> "任务 " + row.get("task_no") + " 超过 " + threshold + " 分钟未完成";
            case "EXPIRY" -> "SKU " + row.get("sku_id") + " 批次 " + row.get("batch_no")
                    + " 效期 " + row.get("expiry_date") + " 剩余不足 " + threshold + " 天";
            default -> "预警命中";
        };
    }

    private static Map<String, Object> pageOut(List<Map<String, Object>> records, Integer total) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : records) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                m.put(k, v != null && ("id".equals(k) || k.endsWith("_id")) ? String.valueOf(v) : v);
            }
            out.add(m);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", out);
        result.put("total", total == null ? 0 : total);
        return result;
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String requireStr(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, key + " 不能为空");
        }
        return String.valueOf(v).trim();
    }

    private static Long num(Object o) {
        return o == null ? null : Long.valueOf(String.valueOf(o));
    }
}
