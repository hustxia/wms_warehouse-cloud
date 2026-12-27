package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.client.FlowClient;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-07/F-08 上半：统一异常单登记→定责→审批→关闭，审批经 HMAC 签名复用 wms-system FlowService。
 *
 * <p>本服务只写主库 wms_exception_order / wms_exception_log，不触碰库存域任何表；
 * 审批状态由 wms-system 的 BuiltinFlowService 直 UPDATE approval_status，业务 status 独立推进。
 */
@Service
public class V32ExceptionService {

    private static final String FLOW_CODE = "wms_exception";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private FlowClient flowClient;

    public Map<String, Object> page(Integer pageNum, Integer pageSize, String exceptionType,
                                    String status, String refOrderNo) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (notBlank(exceptionType)) { where.append(" AND exception_type = ? "); args.add(exceptionType.trim()); }
        if (notBlank(status)) { where.append(" AND status = ? "); args.add(status.trim()); }
        if (notBlank(refOrderNo)) { where.append(" AND ref_order_no LIKE ? "); args.add("%" + refOrderNo.trim() + "%"); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_exception_order" + where, Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_exception_order" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) records.add(stringifyIds(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        return out;
    }

    public Map<String, Object> create(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        List<Map<String, Object>> replay = jdbcTemplate.queryForList(
                "SELECT * FROM wms_exception_order WHERE request_id = ? AND deleted = 0 LIMIT 1", requestId);
        if (!replay.isEmpty()) {
            Map<String, Object> out = stringifyIds(replay.get(0));
            out.put("replayed", true);
            return out;
        }
        String type = requireStr(body, "exceptionType");
        String title = requireStr(body, "title");
        Long id = IdWorker.getId();
        String no = "EX-" + LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%06d", Math.abs(id % 1000000));
        int n = jdbcTemplate.update(
                "INSERT INTO wms_exception_order (id, exception_no, exception_type, warehouse_id, ref_order_type, "
                        + "ref_order_id, ref_order_no, title, content, priority, status, approval_status, request_id, create_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', '0', ?, ?)",
                id, no, type, num(body.get("warehouseId")), str(body.get("refOrderType")),
                num(body.get("refOrderId")), str(body.get("refOrderNo")), title, str(body.get("content")),
                num(body.get("priority")) == null ? 0 : num(body.get("priority")), requestId, operator());
        if (n != 1) throw new BusinessException(BizCode.BIZ_FAIL, "异常单登记失败");
        writeLog(id, "REGISTER", null, "OPEN", str(body.get("content")));
        return Map.of("id", String.valueOf(id), "exceptionNo", no, "status", "OPEN", "approvalStatus", "0");
    }

    public Map<String, Object> assign(Long id, Map<String, Object> body) {
        requireStr(body, "reasonCode");
        String responsible = requireStr(body, "responsible");
        checkUser(responsible);
        int n = jdbcTemplate.update(
                "UPDATE wms_exception_order SET status='ASSIGNED', reason_code=?, responsible=?, update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='OPEN'",
                str(body.get("reasonCode")).trim(), responsible, operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅 OPEN 异常单可定责");
        writeLog(id, "ASSIGN", "OPEN", "ASSIGNED", str(body.get("comment")));
        return Map.of("id", String.valueOf(id), "status", "ASSIGNED", "responsible", responsible);
    }

    public Map<String, Object> submit(Long id, Map<String, Object> body) {
        Map<String, Object> row = requireRow(id);
        if (!"ASSIGNED".equals(str(row.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "未定责的异常单不能提交审批");
        }
        if (!"0".equals(str(row.get("approval_status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "异常单已提交审批");
        }
        flowClient.call("SUBMIT", FLOW_CODE, id, str(body.get("comment")), operator());
        int n = jdbcTemplate.update(
                "UPDATE wms_exception_order SET status='IN_APPROVAL', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='ASSIGNED' AND approval_status='1'",
                operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "审批状态已变化，请刷新后重试");
        writeLog(id, "SUBMIT", "ASSIGNED", "IN_APPROVAL", str(body.get("comment")));
        return Map.of("id", String.valueOf(id), "status", "IN_APPROVAL", "approvalStatus", "1");
    }

    public Map<String, Object> approve(Long id, Map<String, Object> body) {
        requireRow(id);
        flowClient.call("APPROVE", FLOW_CODE, id, str(body.get("comment")), operator());
        int n = jdbcTemplate.update(
                "UPDATE wms_exception_order SET status='RESOLVED', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='IN_APPROVAL' AND approval_status='2'",
                operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "审批状态已变化，请刷新后重试");
        writeLog(id, "APPROVE", "IN_APPROVAL", "RESOLVED", str(body.get("comment")));
        return Map.of("id", String.valueOf(id), "status", "RESOLVED", "approvalStatus", "2");
    }

    public Map<String, Object> reject(Long id, Map<String, Object> body) {
        requireRow(id);
        flowClient.call("REJECT", FLOW_CODE, id, str(body.get("comment")), operator());
        int n = jdbcTemplate.update(
                "UPDATE wms_exception_order SET status='OPEN', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='IN_APPROVAL' AND approval_status='3'",
                operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "审批状态已变化，请刷新后重试");
        writeLog(id, "REJECT", "IN_APPROVAL", "OPEN", str(body.get("comment")));
        return Map.of("id", String.valueOf(id), "status", "OPEN", "approvalStatus", "3");
    }

    public Map<String, Object> resolve(Long id, Map<String, Object> body) {
        int n = jdbcTemplate.update(
                "UPDATE wms_exception_order SET status='RESOLVED', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='ASSIGNED'",
                operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅已定责异常单可直接处理");
        writeLog(id, "RESOLVE", "ASSIGNED", "RESOLVED", str(body.get("comment")));
        return Map.of("id", String.valueOf(id), "status", "RESOLVED");
    }

    public Map<String, Object> close(Long id, Map<String, Object> body) {
        String reason = requireStr(body, "closeReason");
        int n = jdbcTemplate.update(
                "UPDATE wms_exception_order SET status='CLOSED', close_reason=?, closed_at=NOW(), update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='RESOLVED'",
                reason, operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅 RESOLVED 异常单可关闭");
        writeLog(id, "CLOSE", "RESOLVED", "CLOSED", reason);
        return Map.of("id", String.valueOf(id), "status", "CLOSED", "closeReason", reason);
    }

    public Map<String, Object> flow(Long id) {
        requireRow(id);
        String user = operator();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", flowClient.stateOf(FLOW_CODE, id, user));
        out.put("records", flowClient.recordsOf(FLOW_CODE, id, user));
        return out;
    }

    private Map<String, Object> requireRow(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_exception_order WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "异常单不存在：" + id);
        return rows.get(0);
    }

    private void writeLog(Long id, String action, String from, String to, String comment) {
        jdbcTemplate.update(
                "INSERT INTO wms_exception_log (id, exception_id, action, from_status, to_status, operator, comment) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                IdWorker.getId(), id, action, from, to, operator(), comment);
    }

    private void checkUser(String username) {
        Integer ok = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username=? AND deleted=0 "
                        + "AND (lock_until IS NULL OR lock_until < NOW())", Integer.class, username);
        if (ok == null || ok == 0) throw new BusinessException(BizCode.FIELD_READONLY, "责任人不可用：" + username);
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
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
