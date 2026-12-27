package com.wms_warehouse.system;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-09：站内通知（系统域能力，铃铛/未读数全站共用）。
 */
@Service
public class V32NotifyService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> page(Integer pageNum, Integer pageSize, String receiver, Integer readFlag) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        String who = receiver == null || receiver.isBlank() ? "admin" : receiver.trim();
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND receiver = ? ");
        List<Object> args = new ArrayList<>();
        args.add(who);
        if (readFlag != null) {
            where.append(" AND read_flag = ? ");
            args.add(readFlag);
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_notify_message" + where, Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_notify_message" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) records.add(stringifyIds(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        out.put("unread", unread(who));
        return out;
    }

    public Map<String, Object> unread(String receiver) {
        String who = receiver == null || receiver.isBlank() ? "admin" : receiver.trim();
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_notify_message WHERE deleted=0 AND receiver=? AND read_flag=0",
                Integer.class, who);
        return Map.of("unread", n == null ? 0 : n);
    }

    public Map<String, Object> read(Long id, String receiver) {
        String who = receiver == null || receiver.isBlank() ? "admin" : receiver.trim();
        int n = jdbcTemplate.update(
                "UPDATE wms_notify_message SET read_flag=1, read_at=NOW() "
                        + "WHERE id=? AND deleted=0 AND receiver=? AND read_flag=0", id, who);
        if (n != 1) {
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_notify_message WHERE id=? AND deleted=0 AND receiver=?",
                    Integer.class, id, who);
            if (exists == null || exists == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "通知不存在：" + id);
            }
        }
        return Map.of("id", String.valueOf(id), "updated", n, "unread", unread(who).get("unread"));
    }

    public Map<String, Object> readAll(String receiver) {
        String who = receiver == null || receiver.isBlank() ? "admin" : receiver.trim();
        int n = jdbcTemplate.update(
                "UPDATE wms_notify_message SET read_flag=1, read_at=NOW() "
                        + "WHERE deleted=0 AND receiver=? AND read_flag=0", who);
        return Map.of("updated", n, "unread", 0);
    }

    /** 供预警/异常经内部签名入口投递；同标题+同接收人+同关联ID当日不重复投 */
    public Map<String, Object> internalSend(Map<String, Object> body) {
        String title = str(body.get("title"));
        if (title == null || title.isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "通知标题不能为空");
        }
        String receivers = str(body.get("receivers"));
        if (receivers == null || receivers.isBlank()) receivers = "admin";
        String msgType = str(body.get("msgType"));
        if (msgType == null || msgType.isBlank()) msgType = "ALERT";
        Object ref = body.get("refId");
        Long refId = ref == null ? null : Long.valueOf(String.valueOf(ref));
        int created = 0;
        for (String raw : receivers.split(",")) {
            String who = raw.trim();
            if (who.isEmpty()) continue;
            Integer dup = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_notify_message WHERE deleted=0 AND receiver=? AND title=? "
                            + "AND msg_type=? AND (ref_id <=> ?) AND create_time >= CURDATE()",
                    Integer.class, who, title, msgType, refId);
            if (dup != null && dup > 0) continue;
            Long id = IdWorker.getId();
            String msgNo = "NM-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                    + "-" + String.format("%04d", Math.abs(id % 10000));
            jdbcTemplate.update(
                    "INSERT INTO wms_notify_message (id, msg_no, title, content, msg_type, ref_id, receiver, read_flag) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, 0)",
                    id, msgNo, title, str(body.get("content")), msgType, refId, who);
            created++;
        }
        return Map.of("created", created);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Map<String, Object> stringifyIds(Map<String, Object> src) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : src.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            out.put(k, v != null && ("id".equals(k) || k.endsWith("_id")) ? String.valueOf(v) : v);
        }
        return out;
    }
}
