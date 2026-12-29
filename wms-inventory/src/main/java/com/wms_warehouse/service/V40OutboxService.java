package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V4.0 F-02：本地消息表(outbox) + 指数退避补偿 + 死信人工重放。
 *
 * <p>与库存写在同一事务内 enqueue（由业务侧调用），保证「本地成功必有消息」；
 * 补偿按唯一键 {@code (event_type, biz_key)} 保证重投不产生二次库存变动。
 */
@DS("master")
@Service
public class V40OutboxService {

    private static final int[] BACKOFF_MINUTES = {1, 5, 15, 60, 360};

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private ObjectMapper objectMapper;

    public Map<String, Object> enqueue(Map<String, Object> body) {
        Long ownerId = num(body.get("ownerId"));
        if (ownerId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId 不能为空");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String eventType = str(body.get("eventType"));
        String bizKey = str(body.get("bizKey"));
        if (eventType == null || bizKey == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "eventType 与 bizKey 不能为空");
        }
        String payload = body.get("payload") == null ? "{}" : toJson(body.get("payload"));
        int maxAttempt = body.get("maxAttempt") == null ? 5 : Integer.parseInt(String.valueOf(body.get("maxAttempt")));
        String messageNo = "OUTBOX-" + System.nanoTime();
        int inserted = jdbcTemplate.update("""
                INSERT IGNORE INTO wms_outbox_message
                    (message_no, owner_id, event_type, biz_key, payload, status, attempt, max_attempt, create_by)
                VALUES (?, ?, ?, ?, ?, 'PENDING', 0, ?, ?)
                """, messageNo, ownerId, eventType, bizKey, payload, maxAttempt,
                UserContext.getUsername() == null ? "system" : UserContext.getUsername());
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT id, message_no, status, attempt, max_attempt FROM wms_outbox_message WHERE event_type=? AND biz_key=?",
                eventType, bizKey);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(row.get("id")));
        out.put("messageNo", row.get("message_no"));
        out.put("status", row.get("status"));
        out.put("attempt", row.get("attempt"));
        out.put("maxAttempt", row.get("max_attempt"));
        out.put("duplicated", inserted == 0);
        return out;
    }

    public Map<String, Object> page(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerFilter(where, args, body.get("ownerId"));
        if (str(body.get("status")) != null) {
            where.append(" AND status = ? ");
            args.add(str(body.get("status")));
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_outbox_message " + where, Integer.class, args.toArray());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, message_no, owner_id, event_type, biz_key, payload, status, attempt, max_attempt,
                       next_retry_at, last_error, sent_at, create_time
                FROM wms_outbox_message """ + where + " ORDER BY id DESC LIMIT ?, ?",
                concat(args, (pageNum - 1) * pageSize, pageSize).toArray());
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", strIds(rows));
    }

    /** 补偿扫描：失败按退避留 PENDING/FAILED，超限进死信；成功置 SENT */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> compensate(Map<String, Object> body) {
        int limit = body.get("limit") == null ? 50 : Integer.parseInt(String.valueOf(body.get("limit")));
        boolean forceFail = Boolean.parseBoolean(String.valueOf(body.getOrDefault("forceFail", "false")));
        List<Map<String, Object>> pending = jdbcTemplate.queryForList("""
                SELECT * FROM wms_outbox_message
                WHERE deleted = 0 AND status IN ('PENDING','FAILED')
                  AND (next_retry_at IS NULL OR next_retry_at <= NOW())
                ORDER BY id ASC LIMIT ?
                """, limit);
        int sent = 0, retried = 0, dead = 0;
        List<Map<String, Object>> results = new ArrayList<>();
        for (Map<String, Object> msg : pending) {
            long id = num(msg.get("id"));
            int attempt = num(msg.get("attempt")).intValue() + 1;
            int maxAttempt = num(msg.get("max_attempt")).intValue();
            boolean fail = forceFail || isSimulatedFailure(String.valueOf(msg.get("payload")));
            if (!fail) {
                jdbcTemplate.update("""
                        UPDATE wms_outbox_message SET status='SENT', attempt=?, sent_at=NOW(),
                               next_retry_at=NULL, last_error=NULL, update_time=NOW()
                        WHERE id=? AND status IN ('PENDING','FAILED')
                        """, attempt, id);
                sent++;
                results.add(Map.of("id", String.valueOf(id), "result", "SENT", "attempt", attempt));
                continue;
            }
            String error = "投递失败（模拟故障/目标不可用）";
            if (attempt >= maxAttempt) {
                jdbcTemplate.update("""
                        UPDATE wms_outbox_message SET status='DEAD', attempt=?, last_error=?,
                               next_retry_at=NULL, update_time=NOW()
                        WHERE id=?
                        """, attempt, error, id);
                jdbcTemplate.update("""
                        INSERT IGNORE INTO wms_dead_letter
                            (source, message_id, message_no, owner_id, biz_key, payload, error_msg, status, create_by)
                        VALUES ('OUTBOX', ?, ?, ?, ?, ?, ?, 'OPEN', 'system')
                        """, id, msg.get("message_no"), msg.get("owner_id"), msg.get("biz_key"),
                        msg.get("payload"), error);
                dead++;
                results.add(Map.of("id", String.valueOf(id), "result", "DEAD", "attempt", attempt));
            } else {
                LocalDateTime next = LocalDateTime.now().plusMinutes(BACKOFF_MINUTES[Math.min(attempt - 1, BACKOFF_MINUTES.length - 1)]);
                jdbcTemplate.update("""
                        UPDATE wms_outbox_message SET status='FAILED', attempt=?, last_error=?,
                               next_retry_at=?, update_time=NOW()
                        WHERE id=?
                        """, attempt, error, next, id);
                retried++;
                results.add(Map.of("id", String.valueOf(id), "result", "RETRY", "attempt", attempt, "nextRetryAt", next.toString()));
            }
        }
        return Map.of("scanned", pending.size(), "sent", sent, "retried", retried, "dead", dead, "results", results);
    }

    public Map<String, Object> deadLetterPage(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendOwnerFilter(where, args, body.get("ownerId"));
        if (str(body.get("status")) != null) {
            where.append(" AND status = ? ");
            args.add(str(body.get("status")));
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_dead_letter " + where, Integer.class, args.toArray());
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, source, message_id, message_no, owner_id, biz_key, payload, error_msg, status,
                       replayed_by, replayed_at, create_time
                FROM wms_dead_letter """ + where + " ORDER BY id DESC LIMIT ?, ?",
                concat(args, (pageNum - 1) * pageSize, pageSize).toArray());
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", strIds(rows));
    }

    /** 人工重放死信：保留原业务幂等键，重置消息 PENDING，死信置 REPLAYED */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> replayDeadLetter(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_dead_letter WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "死信不存在：" + id);
        }
        Map<String, Object> dl = rows.get(0);
        ownerScopeGuard.assertQueryAllowed(num(dl.get("owner_id")));
        if (!"OPEN".equals(String.valueOf(dl.get("status")))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "死信已处理，不可重复重放");
        }
        String source = String.valueOf(dl.get("source"));
        if ("OUTBOX".equals(source) && dl.get("message_id") != null) {
            jdbcTemplate.update("""
                    UPDATE wms_outbox_message SET status='PENDING', attempt=0, next_retry_at=NULL,
                           last_error=NULL, update_time=NOW() WHERE id=?
                    """, dl.get("message_id"));
        }
        jdbcTemplate.update("""
                UPDATE wms_dead_letter SET status='REPLAYED', replayed_by=?, replayed_at=NOW(), update_time=NOW()
                WHERE id=? AND status='OPEN'
                """, UserContext.getUsername() == null ? "system" : UserContext.getUsername(), id);
        return Map.of("id", String.valueOf(id), "status", "REPLAYED", "bizKey", dl.get("biz_key"), "source", source);
    }

    private boolean isSimulatedFailure(String payload) {
        return payload != null && payload.contains("\"simulateFail\":true");
    }

    private void appendOwnerFilter(StringBuilder where, List<Object> args, Object ownerParam) {
        java.util.Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND owner_id IN (").append(placeholders(allowed.size())).append(") ");
                args.addAll(allowed);
            }
        } else if (ownerParam != null) {
            ownerScopeGuard.assertQueryAllowed(num(ownerParam));
            where.append(" AND owner_id = ? ");
            args.add(num(ownerParam));
        }
    }

    private static String placeholders(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static List<Object> concat(List<Object> base, int offset, int limit) {
        List<Object> out = new ArrayList<>(base);
        out.add(offset);
        out.add(limit);
        return out;
    }

    private static List<Map<String, Object>> strIds(List<Map<String, Object>> rows) {
        for (Map<String, Object> r : rows) {
            for (String key : List.of("id", "owner_id", "message_id", "max_attempt", "attempt")) {
                if (r.containsKey(key) && r.get(key) != null) {
                    r.put(key, String.valueOf(r.get(key)));
                }
            }
        }
        return rows;
    }

    private static Long num(Object o) {
        return o == null ? null : Long.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "payload 无法序列化为 JSON");
        }
    }
}
