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
import java.sql.Timestamp;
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
 * V7.1 F-01/F-02：出库单承诺时效（口径配置 + 创建/分页/详情）与时效判定预警（扫描 + 只追加超时日志）。
 *
 * <p>口径约定：承诺时效**不落在代码里**，而是从 {@code wms_sla_policy} 列转行规则中取
 * 「按承运商 / 按客户 / 默认」三类命中规则里的**最小时效**（MIN(promise_minutes)）——
 * 加一条规则只 INSERT 一行，零 DDL。
 * <p>{@code promise_time} / {@code calculated_by} / {@code status} / {@code breached_at} 是业务字段，
 * 后端只回显不接收改写（传了就 40001 拒绝）。
 * <p>本服务**不写任何库存数量**：出库域与库存中心的边界是 {@code InventoryCoreService}（经 Feign 内部接口），
 * 时效与短拣闭环都不产生库存变动。
 */
@Service
public class V71OutboundSlaService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final List<String> PROMISE_TYPES = List.of("PICK_DONE", "SHIP_OUT");
    private static final Map<String, String> PROMISE_LABELS = Map.of(
            "PICK_DONE", "拣货完成时限", "SHIP_OUT", "发运出库时限");
    private static final List<String> SCOPE_TYPES = List.of("DEFAULT", "CARRIER", "CUSTOMER");
    private static final Map<String, String> SCOPE_LABELS = Map.of(
            "DEFAULT", "默认口径", "CARRIER", "按承运商", "CUSTOMER", "按客户");
    private static final Map<String, String> SLA_STATUS_LABELS = Map.of(
            "NORMAL", "时效正常", "AT_RISK", "临近超时", "BREACHED", "已超时");
    /** 业务字段（只回显不接收改写） */
    private static final List<String> READONLY_FIELDS = List.of(
            "status", "promiseTime", "calculatedBy", "breachedAt", "promiseMinutes", "atRiskMinutes", "policyCode");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== F-01 元数据与口径配置 ====================

    /** 元数据：枚举唯一真源 + 当前范围 + 生效口径规则（前端不再维护第二份中文映射）。 */
    public Map<String, Object> meta() {
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("promiseTypes", PROMISE_LABELS);
        enums.put("slaStatuses", SLA_STATUS_LABELS);
        enums.put("scopeTypes", SCOPE_LABELS);
        enums.put("readonlyFields", READONLY_FIELDS);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", "V7.1");
        out.put("enums", enums);
        out.put("caliberNote", "promise_time = 时间基准 + MIN(命中规则的 promise_minutes)，"
                + "命中范围含 DEFAULT / 同承运商 / 同客户；剩余分钟 <= 命中规则的 at_risk_minutes 判定 AT_RISK，"
                + "剩余分钟 <= 0 判定 BREACHED 并只追加超时日志");
        out.put("noInventoryWrite", true);
        out.put("policies", policyRows(Map.of("enabled", 1)));
        out.put("warehouseScope", allowedWhs == null ? "ALL"
                : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("ownerScope", allowedOwners == null ? "ALL"
                : allowedOwners.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        return out;
    }

    public Map<String, Object> policyPage(Map<String, Object> body) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        String scopeType = str(body, "scopeType");
        if (StringUtils.hasText(scopeType)) {
            if (!SCOPE_TYPES.contains(scopeType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "scopeType 必须为 DEFAULT/CARRIER/CUSTOMER");
            }
            where.append(" AND scope_type = ? ");
            args.add(scopeType);
        }
        String promiseType = str(body, "promiseType");
        if (StringUtils.hasText(promiseType)) {
            if (!PROMISE_TYPES.contains(promiseType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "promiseType 必须为 PICK_DONE/SHIP_OUT");
            }
            where.append(" AND promise_type = ? ");
            args.add(promiseType);
        }
        String carrier = str(body, "carrier");
        if (StringUtils.hasText(carrier)) {
            where.append(" AND carrier LIKE ? ");
            args.add("%" + carrier.trim() + "%");
        }
        Long customerId = lng(body, "customerId");
        if (customerId != null && customerId != 0) {
            where.append(" AND customer_id = ? ");
            args.add(customerId);
        }
        Integer enabled = intOrNull(body, "enabled");
        if (enabled != null) {
            where.append(" AND enabled = ? ");
            args.add(enabled);
        }
        int total = count("SELECT COUNT(*) FROM wms_sla_policy" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT * FROM wms_sla_policy" + where
                + " ORDER BY promise_type ASC, promise_minutes ASC, priority ASC, id ASC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        for (Map<String, Object> r : records) {
            r.put("scopeTypeLabel", SCOPE_LABELS.getOrDefault(String.valueOf(r.get("scopeType")), "未知"));
            r.put("promiseTypeLabel", PROMISE_LABELS.getOrDefault(String.valueOf(r.get("promiseType")), "未知"));
        }
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("caliberNote", "新增/调整时效口径只 INSERT/UPDATE 规则行，零 DDL；同一单命中多条规则时取最小时效");
        return out;
    }

    /** 口径规则新增/更新（幂等）：同 (范围, 承运商, 客户, 承诺节点) 唯一，重复新增直接拒绝提示按 id 更新。 */
    public Map<String, Object> policySave(Map<String, Object> body) {
        return write(str(body, "requestId"), "V71_SLA_POLICY_SAVE", () -> {
            Long id = lng(body, "id");
            String scopeType = str(body, "scopeType");
            if (!SCOPE_TYPES.contains(scopeType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "scopeType 必填且必须为 DEFAULT/CARRIER/CUSTOMER");
            }
            String promiseType = str(body, "promiseType");
            if (!PROMISE_TYPES.contains(promiseType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "promiseType 必填且必须为 PICK_DONE/SHIP_OUT");
            }
            String carrier = "CARRIER".equals(scopeType) ? nvl(str(body, "carrier")) : "";
            Long customerId = "CUSTOMER".equals(scopeType) ? lng(body, "customerId") : null;
            if ("CARRIER".equals(scopeType) && !StringUtils.hasText(carrier)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "scopeType=CARRIER 时 carrier 必填");
            }
            if ("CUSTOMER".equals(scopeType) && (customerId == null || customerId <= 0)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "scopeType=CUSTOMER 时 customerId 必填且大于 0");
            }
            long custKey = customerId == null ? 0L : customerId;
            Integer promiseMinutes = intOrNull(body, "promiseMinutes");
            if (promiseMinutes == null || promiseMinutes <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "promiseMinutes 必填且大于 0");
            }
            Integer atRiskMinutes = intOrNull(body, "atRiskMinutes");
            if (atRiskMinutes == null) {
                atRiskMinutes = 30;
            }
            if (atRiskMinutes < 0 || atRiskMinutes > promiseMinutes) {
                throw new BusinessException(BizCode.BIZ_FAIL, "atRiskMinutes 必须 >= 0 且 <= promiseMinutes（临界阈值不能超过承诺时效）");
            }
            Integer enabled = intOrNull(body, "enabled");
            if (enabled == null) {
                enabled = 1;
            }
            Integer priority = intOrNull(body, "priority");
            if (priority == null) {
                priority = 100;
            }
            String remark = str(body, "remark");

            Map<String, Object> existScope = one("SELECT id, policy_code FROM wms_sla_policy "
                            + "WHERE scope_type = ? AND carrier = ? AND customer_id = ? AND promise_type = ? AND deleted = 0",
                    scopeType, carrier, custKey, promiseType);
            if (id == null) {
                if (existScope != null) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "同范围同承诺节点的时效口径已存在，请按 id 更新：" + existScope.get("policyCode"));
                }
                String policyCode = str(body, "policyCode");
                if (!StringUtils.hasText(policyCode)) {
                    policyCode = nextNo("V71-POLICY");
                }
                long newId = IdWorker.getId();
                update("""
                        INSERT INTO wms_sla_policy
                          (id, policy_code, scope_type, carrier, customer_id, promise_type, promise_minutes,
                           at_risk_minutes, enabled, priority, remark, request_id, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, newId, policyCode, scopeType, carrier, custKey, promiseType, promiseMinutes,
                        atRiskMinutes, enabled, priority, remark, str(body, "requestId"), operator(), operator());
                Map<String, Object> out = one("SELECT * FROM wms_sla_policy WHERE id = ?", newId);
                out.put("created", true);
                return out;
            }
            if (existScope != null && !String.valueOf(existScope.get("id")).equals(String.valueOf(id))) {
                throw new BusinessException(BizCode.FIELD_READONLY,
                        "目标范围已被其它规则占用，请先停用冲突规则：" + existScope.get("policyCode"));
            }
            int n = update("""
                    UPDATE wms_sla_policy SET scope_type = ?, carrier = ?, customer_id = ?, promise_type = ?,
                      promise_minutes = ?, at_risk_minutes = ?, enabled = ?, priority = ?, remark = ?, update_by = ?
                    WHERE id = ? AND deleted = 0
                    """, scopeType, carrier, custKey, promiseType, promiseMinutes, atRiskMinutes, enabled,
                    priority, remark, operator(), id);
            if (n != 1) {
                throw new BusinessException(BizCode.NOT_FOUND, "时效口径规则不存在：" + id);
            }
            Map<String, Object> out = one("SELECT * FROM wms_sla_policy WHERE id = ?", id);
            out.put("created", false);
            return out;
        });
    }

    // ==================== F-01 承诺时效创建 / 分页 / 详情 ====================

    /**
     * 创建承诺时效：口径由 {@code wms_sla_policy} 计算，业务字段（promise_time/status/calculated_by/breached_at）不接受入参改写。
     * 同 (order_id, promise_type) 已存在时直接回放既有行并标记 reused=true（不重复建单）。
     */
    public Map<String, Object> slaCreate(Map<String, Object> body) {
        rejectReadOnlyFields(body);
        return write(str(body, "requestId"), "V71_SLA_CREATE", () -> {
            String orderNo = str(body, "orderNo");
            if (!StringUtils.hasText(orderNo)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "orderNo 必填");
            }
            String promiseType = str(body, "promiseType");
            if (!PROMISE_TYPES.contains(promiseType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "promiseType 必填且必须为 PICK_DONE/SHIP_OUT");
            }
            Map<String, Object> order = requireOrder(orderNo);
            Long orderId = toLong(order.get("id"));
            Long wh = toLong(order.get("warehouseId"));
            Long ow = toLong(order.get("ownerId"));
            warehouseScopeGuard.assertWriteWarehouse(wh);
            ownerScopeGuard.assertOwnerAllowed(ow);
            String orderStatus = String.valueOf(order.get("status"));
            if ("SHIPPED".equals(orderStatus) || "CANCELLED".equals(orderStatus)) {
                throw new BusinessException(BizCode.FIELD_READONLY,
                        "已终态出库单不可创建承诺时效，当前状态：" + orderStatus);
            }

            Map<String, Object> exist = one("SELECT * FROM wms_outbound_sla "
                    + "WHERE order_id = ? AND promise_type = ? AND deleted = 0", orderId, promiseType);
            if (exist != null) {
                exist.put("reused", true);
                exist.put("promiseTypeLabel", PROMISE_LABELS.getOrDefault(promiseType, promiseType));
                exist.put("statusLabel", SLA_STATUS_LABELS.getOrDefault(String.valueOf(exist.get("status")), "未知"));
                return exist;
            }

            String carrier = nvl(strOf(order.get("carrier")));
            long customerId = order.get("customerId") == null ? 0L : toLong(order.get("customerId"));
            List<Map<String, Object>> matched = matchingPolicies(carrier, customerId, promiseType);
            if (matched.isEmpty()) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "未找到匹配的时效口径配置（wms_sla_policy），请先按承运商/客户或默认口径配置规则");
            }
            Map<String, Object> rule = matched.get(0);
            int promiseMinutes = ((Number) rule.get("promiseMinutes")).intValue();
            int atRiskMinutes = ((Number) rule.get("atRiskMinutes")).intValue();
            LocalDateTime base = baseTime(body);
            LocalDateTime promiseTime = base.plusMinutes(promiseMinutes);
            String calculatedBy = caliberText(matched, promiseMinutes);

            long id = IdWorker.getId();
            String slaNo = nextNo("V71-SLA");
            update("""
                    INSERT INTO wms_outbound_sla
                      (id, sla_no, order_id, order_no, warehouse_id, owner_id, customer_id, carrier, promise_type,
                       promise_time, base_time, promise_minutes, at_risk_minutes, policy_code, calculated_by,
                       status, request_id, remark, create_by, update_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NORMAL', ?, ?, ?, ?)
                    """, id, slaNo, orderId, orderNo, wh, ow, customerId, carrier, promiseType,
                    ts(promiseTime), ts(base), promiseMinutes, atRiskMinutes, String.valueOf(rule.get("policyCode")),
                    calculatedBy, str(body, "requestId"), str(body, "remark"), operator(), operator());

            Map<String, Object> out = one("SELECT * FROM wms_outbound_sla WHERE id = ?", id);
            out.put("reused", false);
            out.put("promiseTypeLabel", PROMISE_LABELS.getOrDefault(promiseType, promiseType));
            out.put("statusLabel", SLA_STATUS_LABELS.getOrDefault(String.valueOf(out.get("status")), "未知"));
            out.put("matchedRules", matched.stream().map(r -> r.get("scopeType") + ":"
                    + ("DEFAULT".equals(r.get("scopeType")) ? "-"
                    : ("CARRIER".equals(r.get("scopeType")) ? r.get("carrier") : r.get("customerId")))
                    + "=" + r.get("promiseMinutes")).collect(Collectors.toList()));
            out.put("noInventoryWrite", true);
            return out;
        });
    }

    public Map<String, Object> slaPage(Map<String, Object> body) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 ");
        appendSlaFilters(where, args, body, true);
        int total = count("SELECT COUNT(*) FROM wms_outbound_sla s" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT s.*, "
                + "TIMESTAMPDIFF(MINUTE, NOW(), s.promise_time) AS remain_minutes "
                + "FROM wms_outbound_sla s" + where
                + " ORDER BY s.promise_time ASC, s.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : records) {
            decorateSla(r);
        }
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("caliberNote", "remainMinutes <= 0 为已超时；remainMinutes <= atRiskMinutes 为临近超时；口径快照留在行上，规则后改不影响存量");
        return out;
    }

    public Map<String, Object> slaDetail(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        }
        Map<String, Object> row = one("SELECT s.*, TIMESTAMPDIFF(MINUTE, NOW(), s.promise_time) AS remain_minutes "
                + "FROM wms_outbound_sla s WHERE s.id = ? AND s.deleted = 0", id);
        if (row == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "承诺时效不存在：" + id);
        }
        warehouseScopeGuard.assertQueryWarehouse(toLong(row.get("warehouseId")));
        ownerScopeGuard.assertQueryAllowed(toLong(row.get("ownerId")));
        decorateSla(row);
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("order", one("SELECT id, order_no, status, warehouse_id, owner_id, customer_id, carrier "
                + "FROM wms_outbound_order WHERE id = ? AND deleted = 0", toLong(row.get("orderId"))));
        out.put("breachLogs", rows("SELECT * FROM wms_sla_breach_log WHERE sla_id = ? ORDER BY breached_at DESC", id));
        out.put("policy", one("SELECT * FROM wms_sla_policy WHERE policy_code = ? AND deleted = 0",
                row.get("policyCode")));
        return out;
    }

    // ==================== F-02 时效判定与预警（扫描 + 只追加超时日志） ====================

    /**
     * 判定扫描：剩余分钟 <= 0 → BREACHED（并只追加一条超时日志，唯一键 sla_id+promise_type 保证不重复）；
     * 剩余分钟 <= 命中口径的 at_risk_minutes → AT_RISK。重复扫描对已判定行零写入。
     */
    public Map<String, Object> slaScan(Map<String, Object> body) {
        return write(str(body, "requestId"), "V71_SLA_SCAN", () -> {
            Long wh = lng(body, "warehouseId");
            Long ow = lng(body, "ownerId");
            if (wh != null) {
                warehouseScopeGuard.assertWriteWarehouse(wh);
            } else {
                Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
                if (allowed != null && allowed.isEmpty()) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "无权操作该仓库数据");
                }
            }
            if (ow != null) {
                ownerScopeGuard.assertOwnerAllowed(ow);
            } else {
                Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
                if (allowedOwners != null && allowedOwners.isEmpty()) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "无权访问该货主资源");
                }
            }
            int limit = intOrNull(body, "limit") == null ? 500 : Math.min(2000, Math.max(1, intOrNull(body, "limit")));
            List<Object> args = new ArrayList<>();
            StringBuilder where = new StringBuilder(" WHERE s.deleted = 0 ");
            appendScopeOnly(where, args, body);
            String orderNo = str(body, "orderNo");
            if (StringUtils.hasText(orderNo)) {
                where.append(" AND s.order_no LIKE ? ");
                args.add("%" + orderNo.trim() + "%");
            }
            String promiseType = str(body, "promiseType");
            if (StringUtils.hasText(promiseType)) {
                if (!PROMISE_TYPES.contains(promiseType)) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "promiseType 必须为 PICK_DONE/SHIP_OUT");
                }
                where.append(" AND s.promise_type = ? ");
                args.add(promiseType);
            }
            args.add(limit);
            List<Map<String, Object>> targets = rows("SELECT s.id, s.sla_no, s.order_id, s.order_no, s.warehouse_id, "
                    + "s.owner_id, s.promise_type, s.promise_time, s.at_risk_minutes, s.policy_code, s.status, "
                    + "TIMESTAMPDIFF(MINUTE, NOW(), s.promise_time) AS remain_minutes "
                    + "FROM wms_outbound_sla s" + where
                    + " ORDER BY s.promise_time ASC, s.id ASC LIMIT ?", args.toArray());

            int atRisk = 0;
            int breached = 0;
            int logsAdded = 0;
            for (Map<String, Object> t : targets) {
                long slaId = toLong(t.get("id"));
                int remain = t.get("remainMinutes") == null ? 0 : ((Number) t.get("remainMinutes")).intValue();
                int atRiskMinutes = t.get("atRiskMinutes") == null ? 0 : ((Number) t.get("atRiskMinutes")).intValue();
                if (remain <= 0) {
                    int n = update("UPDATE wms_outbound_sla SET status = 'BREACHED', "
                                    + "breached_at = COALESCE(breached_at, NOW()), scanned_at = NOW(), update_by = ? "
                                    + "WHERE id = ? AND deleted = 0 AND status IN ('NORMAL', 'AT_RISK')",
                            operator(), slaId);
                    if (n == 1) {
                        breached++;
                    }
                    int logN = update("""
                            INSERT IGNORE INTO wms_sla_breach_log
                              (id, log_no, sla_id, sla_no, order_id, order_no, warehouse_id, owner_id, promise_type,
                               promise_time, breached_at, delay_minutes, policy_code, operator, remark,
                               request_id, create_by, update_by)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, ?, ?, ?, ?, ?, ?)
                            """, IdWorker.getId(), nextNo("V71-BL"), slaId, t.get("slaNo"), toLong(t.get("orderId")),
                            t.get("orderNo"), toLong(t.get("warehouseId")), toLong(t.get("ownerId")),
                            t.get("promiseType"), t.get("promiseTime"), Math.abs(remain), t.get("policyCode"),
                            operator(), "超时扫描判定：承诺时间已过 " + Math.abs(remain) + " 分钟",
                            str(body, "requestId"), operator(), operator());
                    if (logN == 1) {
                        logsAdded++;
                    }
                } else if (remain <= atRiskMinutes) {
                    int n = update("UPDATE wms_outbound_sla SET status = 'AT_RISK', scanned_at = NOW(), update_by = ? "
                            + "WHERE id = ? AND deleted = 0 AND status = 'NORMAL'", operator(), slaId);
                    if (n == 1) {
                        atRisk++;
                    }
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("scanned", targets.size());
            out.put("atRisk", atRisk);
            out.put("breached", breached);
            out.put("logsAdded", logsAdded);
            out.put("limit", limit);
            out.put("noInventoryWrite", true);
            out.put("caliberNote", "重复扫描不会重复落超时日志（uk sla_id + promise_type）；超时日志只追加，无改删端点");
            return out;
        });
    }

    /** 超时日志分页（只读，无改删端点）。 */
    public Map<String, Object> breachPage(Map<String, Object> body) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE b.deleted = 0 ");
        String orderNo = str(body, "orderNo");
        if (StringUtils.hasText(orderNo)) {
            where.append(" AND b.order_no LIKE ? ");
            args.add("%" + orderNo.trim() + "%");
        }
        String promiseType = str(body, "promiseType");
        if (StringUtils.hasText(promiseType)) {
            where.append(" AND b.promise_type = ? ");
            args.add(promiseType);
        }
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND b.warehouse_id = ? ");
            args.add(wh);
        } else {
            Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) {
                    where.append(" AND 1 = 0 ");
                } else {
                    where.append(" AND b.warehouse_id IN (")
                            .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
        Long ow = lng(body, "ownerId");
        if (ow != null) {
            ownerScopeGuard.assertQueryAllowed(ow);
            where.append(" AND b.owner_id = ? ");
            args.add(ow);
        } else {
            Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
            if (allowedOwners != null) {
                if (allowedOwners.isEmpty()) {
                    where.append(" AND 1 = 0 ");
                } else {
                    where.append(" AND b.owner_id IN (")
                            .append(allowedOwners.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
        int total = count("SELECT COUNT(*) FROM wms_sla_breach_log b" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT b.* FROM wms_sla_breach_log b" + where
                + " ORDER BY b.breached_at DESC, b.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : records) {
            r.put("promiseTypeLabel", PROMISE_LABELS.getOrDefault(String.valueOf(r.get("promiseType")), "未知"));
        }
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("appendOnly", true);
        return out;
    }

    // ==================== 内部工具 ====================

    /** 业务字段只读：传了就不接收（前端同步禁用输入）。 */
    private void rejectReadOnlyFields(Map<String, Object> body) {
        for (String f : READONLY_FIELDS) {
            Object v = body.get(f);
            if (v != null && StringUtils.hasText(String.valueOf(v))) {
                throw new BusinessException(BizCode.FIELD_READONLY,
                        "业务字段只读，不接受改写：" + f + "（由时效口径规则计算）");
            }
        }
    }

    private void appendSlaFilters(StringBuilder where, List<Object> args, Map<String, Object> body, boolean query) {
        String orderNo = str(body, "orderNo");
        if (StringUtils.hasText(orderNo)) {
            where.append(" AND s.order_no LIKE ? ");
            args.add("%" + orderNo.trim() + "%");
        }
        String promiseType = str(body, "promiseType");
        if (StringUtils.hasText(promiseType)) {
            where.append(" AND s.promise_type = ? ");
            args.add(promiseType);
        }
        String status = str(body, "status");
        if (StringUtils.hasText(status)) {
            where.append(" AND s.status = ? ");
            args.add(status);
        }
        appendScopeOnly(where, args, body);
    }

    /** 仓库/货主范围收窄（查询按授权集合，越权显式条件直接 403/40001）。 */
    private void appendScopeOnly(StringBuilder where, List<Object> args, Map<String, Object> body) {
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND s.warehouse_id = ? ");
            args.add(wh);
        } else {
            Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) {
                    where.append(" AND 1 = 0 ");
                } else {
                    where.append(" AND s.warehouse_id IN (")
                            .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
        Long ow = lng(body, "ownerId");
        if (ow != null) {
            ownerScopeGuard.assertQueryAllowed(ow);
            where.append(" AND s.owner_id = ? ");
            args.add(ow);
        } else {
            Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
            if (allowedOwners != null) {
                if (allowedOwners.isEmpty()) {
                    where.append(" AND 1 = 0 ");
                } else {
                    where.append(" AND s.owner_id IN (")
                            .append(allowedOwners.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
    }

    /** 命中口径规则（DEFAULT / 同承运商 / 同客户），按最小时效排序，取第一条作为承诺时长。 */
    private List<Map<String, Object>> matchingPolicies(String carrier, long customerId, String promiseType) {
        return rows("SELECT policy_code, scope_type, carrier, customer_id, promise_minutes, at_risk_minutes "
                        + "FROM wms_sla_policy WHERE deleted = 0 AND enabled = 1 AND promise_type = ? "
                        + "AND (scope_type = 'DEFAULT' OR (scope_type = 'CARRIER' AND carrier = ?) "
                        + "OR (scope_type = 'CUSTOMER' AND customer_id = ?)) "
                        + "ORDER BY promise_minutes ASC, priority ASC, id ASC LIMIT 5",
                promiseType, nvl(carrier), customerId);
    }

    private static String caliberText(List<Map<String, Object>> matched, int minutes) {
        List<String> parts = new ArrayList<>();
        for (Map<String, Object> r : matched) {
            String scope = String.valueOf(r.get("scopeType"));
            String key = "DEFAULT".equals(scope) ? "-"
                    : ("CARRIER".equals(scope) ? String.valueOf(r.get("carrier")) : String.valueOf(r.get("customerId")));
            parts.add(scope + ":" + key + "=" + r.get("promiseMinutes"));
        }
        return "MIN(" + String.join(", ", parts) + ")=" + minutes + " 分钟";
    }

    private List<Map<String, Object>> policyRows(Map<String, Object> filters) {
        StringBuilder sql = new StringBuilder("SELECT * FROM wms_sla_policy WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Object enabled = filters.get("enabled");
        if (enabled != null) {
            sql.append(" AND enabled = ? ");
            args.add(enabled);
        }
        sql.append(" ORDER BY promise_type ASC, promise_minutes ASC, priority ASC, id ASC LIMIT 50");
        List<Map<String, Object>> list = rows(sql.toString(), args.toArray());
        for (Map<String, Object> r : list) {
            r.put("scopeTypeLabel", SCOPE_LABELS.getOrDefault(String.valueOf(r.get("scopeType")), "未知"));
            r.put("promiseTypeLabel", PROMISE_LABELS.getOrDefault(String.valueOf(r.get("promiseType")), "未知"));
        }
        return list;
    }

    private void decorateSla(Map<String, Object> r) {
        r.put("promiseTypeLabel", PROMISE_LABELS.getOrDefault(String.valueOf(r.get("promiseType")), "未知"));
        r.put("statusLabel", SLA_STATUS_LABELS.getOrDefault(String.valueOf(r.get("status")), "未知"));
        Object remain = r.get("remainMinutes");
        int m = remain == null ? 0 : ((Number) remain).intValue();
        r.put("overdueMinutes", m < 0 ? -m : 0);
        r.put("readonlyFields", READONLY_FIELDS);
    }

    private Map<String, Object> requireOrder(String orderNo) {
        Map<String, Object> order = one("SELECT id, order_no, status, warehouse_id, owner_id, customer_id, carrier "
                + "FROM wms_outbound_order WHERE order_no = ? AND deleted = 0", orderNo.trim());
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderNo);
        }
        return order;
    }

    private static LocalDateTime baseTime(Map<String, Object> body) {
        String raw = str(body, "baseTime");
        if (!StringUtils.hasText(raw)) {
            return LocalDateTime.now();
        }
        String s = raw.trim().replace('T', ' ');
        try {
            if (s.length() == 10) {
                return LocalDateTime.of(java.time.LocalDate.parse(s, DATE_FMT), java.time.LocalTime.MIN);
            }
            return LocalDateTime.parse(s.length() > 19 ? s.substring(0, 19) : s, TS_FMT);
        } catch (DateTimeParseException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "baseTime 格式必须为 yyyy-MM-dd HH:mm:ss");
        }
    }

    private static Timestamp ts(LocalDateTime time) {
        return Timestamp.valueOf(time);
    }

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
            if (val instanceof BigDecimal d) {
                val = d.stripTrailingZeros().toPlainString();
            } else if (val instanceof Timestamp t) {
                val = t.toLocalDateTime().format(TS_FMT);
            } else if (val instanceof LocalDateTime l) {
                val = l.format(TS_FMT);
            } else if (val instanceof java.sql.Date d2) {
                val = d2.toLocalDate().format(DATE_FMT);
            } else if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                val = String.valueOf(val);
            }
            row.put(key, val);
        }
        return row;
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

    private static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String nvl(String s) {
        return s == null ? "" : s;
    }

    private static String strOf(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return null;
        }
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static Integer intOrNull(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return null;
        }
        return Integer.valueOf(String.valueOf(v).trim());
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1 : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return 10;
        }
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
