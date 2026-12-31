package com.wms_warehouse.service;

import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V5.3 M4-5：出库单审核节点（提交审核 → 通过/拒绝）。
 * audit_status 默认 APPROVED（存量与未提交审核的单直通）；仅 submit 过的单进入 PENDING，
 * 由 {@code WmsOutboundBizServiceImpl.allocate} 拒绝待审核/已拒绝的单。
 */
@Service
public class V53OutboundService {

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private WmsIdempotentService idempotentService;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;

    public Map<String, Object> submitAudit(Map<String, Object> body) {
        String orderNo = str(body, "orderNo");
        if (!StringUtils.hasText(orderNo)) throw new BusinessException(BizCode.BIZ_FAIL, "orderNo 必填");
        return idempotent(str(body, "requestId"), "OUTBOUND_SUBMIT_AUDIT", () -> {
            Map<String, Object> o = requireOrder(orderNo);
            warehouseScopeGuard.assertWriteWarehouse(toLong(o.get("warehouse_id")));
            if (!"CREATED".equals(String.valueOf(o.get("status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅 CREATED 状态的出库单可提交审核，当前：" + o.get("status"));
            }
            if (!"APPROVED".equals(String.valueOf(o.get("audit_status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前审核状态不允许提交审核：" + o.get("audit_status"));
            }
            int n = jdbcTemplate.update("UPDATE wms_outbound_order SET audit_status = 'PENDING', audit_by = ?, audit_at = NOW(), "
                    + "audit_remark = NULL, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0 AND status = 'CREATED' AND audit_status = 'APPROVED'", operator(), toLong(o.get("id")));
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "出库单状态已变化，请刷新后重试");
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("orderNo", orderNo);
            r.put("auditStatus", "PENDING");
            return r;
        });
    }

    public Map<String, Object> audit(Map<String, Object> body) {
        String orderNo = str(body, "orderNo");
        if (!StringUtils.hasText(orderNo)) throw new BusinessException(BizCode.BIZ_FAIL, "orderNo 必填");
        if (body.get("approved") == null) throw new BusinessException(BizCode.BIZ_FAIL, "approved 必填（true 通过 / false 拒绝）");
        boolean approved = boolOf(body.get("approved"));
        String remark = str(body, "remark");
        return idempotent(str(body, "requestId"), "OUTBOUND_AUDIT", () -> {
            Map<String, Object> o = requireOrder(orderNo);
            warehouseScopeGuard.assertWriteWarehouse(toLong(o.get("warehouse_id")));
            if (!"PENDING".equals(String.valueOf(o.get("audit_status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前审核状态不允许审批：" + o.get("audit_status"));
            }
            String next = approved ? "APPROVED" : "REJECTED";
            int n = jdbcTemplate.update("UPDATE wms_outbound_order SET audit_status = ?, audit_by = ?, audit_at = NOW(), "
                            + "audit_remark = ?, update_time = NOW() "
                            + "WHERE id = ? AND deleted = 0 AND audit_status = 'PENDING'",
                    next, operator(), remark, toLong(o.get("id")));
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "出库单审核状态已变化，请刷新后重试");
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("orderNo", orderNo);
            r.put("auditStatus", next);
            r.put("auditBy", operator());
            return r;
        });
    }

    public Map<String, Object> page(Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        String auditStatus = str(body, "auditStatus");
        if (StringUtils.hasText(auditStatus)) {
            where.append(" AND audit_status = ? ");
            args.add(auditStatus);
        }
        String orderNo = str(body, "orderNo");
        if (StringUtils.hasText(orderNo)) {
            where.append(" AND order_no LIKE ? ");
            args.add("%" + orderNo + "%");
        }
        Long wh = toLong(body.get("warehouseId"));
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND warehouse_id = ? ");
            args.add(wh);
        } else {
            Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) where.append(" AND 1 = 0 ");
                else where.append(" AND warehouse_id IN (").append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
            }
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_outbound_order" + where, Integer.class, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> raw = jdbcTemplate.queryForList("SELECT id, order_no, status, audit_status, audit_by, audit_at, audit_remark, "
                + "warehouse_id, owner_id, carrier, create_time FROM wms_outbound_order" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object v = e.getValue();
                if (v != null && ("id".equals(key) || key.endsWith("Id"))) v = String.valueOf(v);
                row.put(key, v);
            }
            records.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    private Map<String, Object> requireOrder(String orderNo) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(
                "SELECT id, order_no, status, audit_status, warehouse_id, owner_id FROM wms_outbound_order WHERE order_no = ? AND deleted = 0", orderNo);
        if (list.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderNo);
        return list.get(0);
    }

    private <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay = StringUtils.hasText(requestId)
                ? idempotentService.beginOrReplay(requestId.trim(), action, "") : null;
        if (replay != null) {
            @SuppressWarnings("unchecked")
            T r = (T) replay;
            return r;
        }
        try {
            Map<String, Object> result = body.get();
            if (StringUtils.hasText(requestId)) idempotentService.finish(requestId.trim(), result);
            @SuppressWarnings("unchecked")
            T r = (T) result;
            return r;
        } catch (RuntimeException e) {
            if (StringUtils.hasText(requestId)) {
                try {
                    jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", requestId.trim());
                } catch (RuntimeException ignored) {
                    // 清理失败不掩盖业务异常
                }
            }
            throw e;
        }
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

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String camel(String s) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') up = true;
            else if (up) { sb.append(Character.toUpperCase(c)); up = false; }
            else sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static boolean boolOf(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }
}
