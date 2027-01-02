package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.dto.biz.PutawayRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V7.1 收货-上架闭环补强（F-01 ~ F-05）。
 *
 * <p><b>数据边界</b>：本服务只写主库 wms_warehouse 的 4 张台账表
 * （{@code wms_receive_tolerance} / {@code wms_receive_tolerance_log} /
 * {@code wms_receive_diff} / {@code wms_putaway_override_log}），
 * <b>不持有也不修改任何库存数量</b>。上架执行复用入库域既有的
 * {@link WmsInboundBizService#putaway}（MQ 事务消息 / Feign 回落两条路径都已落到
 * {@code InventoryCoreService}，流水恒等式由该链路保证）。
 *
 * <p><b>只追加表</b>：{@code wms_receive_tolerance_log} 无 deleted 列、无改删端点，查询不拼 deleted = 0。
 *
 * <p><b>幂等</b>：业务写端点（容差校验、差异登记、差异处理、上架覆盖执行）以请求自带
 * {@code requestId} 作幂等键，落在各自的 request_id 唯一索引列上；重复请求直接回放上次结果
 * （{@code replayed:true}），不重复落库。
 */
@Service
public class V71InboundService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");

    /** 容差决策中文穷举（前端枚举唯一真源在 views/v71_inbound/api.js，此处为服务端契约镜像） */
    private static final Map<String, String> DECISIONS = new LinkedHashMap<>();
    private static final Map<String, String> SCOPE_TYPES = new LinkedHashMap<>();
    private static final Map<String, String> DIRECTIONS = new LinkedHashMap<>();
    private static final Map<String, String> DIFF_STATUSES = new LinkedHashMap<>();
    private static final Map<String, String> RULE_STATUSES = new LinkedHashMap<>();
    private static final Map<String, Map<String, String>> DIFF_TRANSITIONS = new LinkedHashMap<>();

    static {
        DECISIONS.put("ALLOW", "容差内放行");
        DECISIONS.put("WARN", "提示放行（超预期但未越容差 / 规则配置为提示）");
        DECISIONS.put("BLOCK", "超容差拦截");
        SCOPE_TYPES.put("SKU", "按 SKU 作用域");
        SCOPE_TYPES.put("SUPPLIER", "按供应商作用域");
        DIRECTIONS.put("OVER", "超收");
        DIRECTIONS.put("SHORT", "短收");
        DIFF_STATUSES.put("OPEN", "待处理");
        DIFF_STATUSES.put("HANDLED", "已处理");
        DIFF_STATUSES.put("CLOSED", "已闭环");
        RULE_STATUSES.put("ENABLED", "生效");
        RULE_STATUSES.put("DISABLED", "失效");
        // 集中管理的差异处理状态机：当前状态 → 允许的下一状态（逗号分隔）
        DIFF_TRANSITIONS.put("OPEN", Map.of("HANDLED", "处理中登记", "CLOSED", "直接闭环"));
        DIFF_TRANSITIONS.put("HANDLED", Map.of("CLOSED", "闭环确认"));
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsInboundBizService inboundBizService;

    // ==================== F-01 元数据（枚举 + 主数据下拉） ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("decisions", DECISIONS);
        enums.put("scopeTypes", SCOPE_TYPES);
        enums.put("diffDirections", DIRECTIONS);
        enums.put("diffStatuses", DIFF_STATUSES);
        enums.put("ruleStatuses", RULE_STATUSES);
        enums.put("diffTransitions", DIFF_TRANSITIONS);
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        Set<Long> allowedWarehouses = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = stringifyIds(rows(
                "SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id"));
        if (allowedWarehouses != null) {
            warehouses.removeIf(w -> !allowedWarehouses.contains(toLong(w.get("id"))));
        }
        out.put("warehouses", warehouses);
        out.put("skus", stringifyIds(rows(
                "SELECT id, sku_code, sku_name FROM wms_sku WHERE deleted = 0 ORDER BY id")));
        out.put("suppliers", stringifyIds(rows(
                "SELECT id, supplier_code, supplier_name FROM wms_supplier WHERE deleted = 0 ORDER BY id")));
        List<Map<String, Object>> orders = stringifyIds(rows(
                "SELECT o.id, o.order_no, o.warehouse_id, o.owner_id, o.supplier_id, o.status "
                        + "FROM wms_inbound_order o WHERE o.deleted = 0 ORDER BY o.id DESC LIMIT 200"));
        if (allowedOwners != null) {
            orders.removeIf(o -> !allowedOwners.contains(toLong(o.get("ownerId"))));
        }
        if (allowedWarehouses != null) {
            orders.removeIf(o -> !allowedWarehouses.contains(toLong(o.get("warehouseId"))));
        }
        out.put("inboundOrders", orders);
        out.put("warehouseScope", allowedWarehouses == null ? "ALL"
                : allowedWarehouses.stream().map(String::valueOf).sorted().toList());
        out.put("currentUser", operator());
        return out;
    }

    // ==================== F-01 收货容差配置（CRUD + 分页，新增规则零 DDL） ====================

    public Map<String, Object> tolerancePage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "rule_no", str(body, "ruleNo"), true);
        appendText(where, args, "rule_name", str(body, "ruleName"), true);
        appendText(where, args, "status", str(body, "status"), false);
        appendText(where, args, "scope_type", str(body, "scopeType"), false);
        if (lng(body, "skuId") != null) {
            where.append(" AND sku_id = ? ");
            args.add(lng(body, "skuId"));
        }
        if (lng(body, "supplierId") != null) {
            where.append(" AND supplier_id = ? ");
            args.add(lng(body, "supplierId"));
        }
        return page("SELECT COUNT(*) FROM wms_receive_tolerance" + where,
                "SELECT * FROM wms_receive_tolerance" + where + " ORDER BY id DESC", args, body);
    }

    public Map<String, Object> toleranceDetail(Map<String, Object> body) {
        Long id = requireLong(body, "id", "规则ID不能为空");
        return one("SELECT * FROM wms_receive_tolerance WHERE id = ? AND deleted = 0", id);
    }

    public Map<String, Object> toleranceSave(Map<String, Object> body, boolean create) {
        String scopeType = requireText(body, "scopeType").toUpperCase();
        if (!SCOPE_TYPES.containsKey(scopeType)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "作用域类型只支持 SKU / SUPPLIER");
        }
        String ruleName = requireText(body, "ruleName");
        Long skuId = lng(body, "skuId");
        Long supplierId = lng(body, "supplierId");
        // 作用域二选一：写错档会让「SKU 规则」永远命不中，属于必须拦在入口的配置错误
        if ("SKU".equals(scopeType)) {
            if (skuId == null) {
                throw new BusinessException(BizCode.FIELD_READONLY, "SKU 作用域必须指定 skuId");
            }
            supplierId = null;
        } else {
            if (supplierId == null) {
                throw new BusinessException(BizCode.FIELD_READONLY, "供应商作用域必须指定 supplierId");
            }
            skuId = null;
        }
        BigDecimal overRatio = ratio(body, "overRatio");
        BigDecimal underRatio = ratio(body, "underRatio");
        Integer block = body.get("block") == null ? null : Integer.valueOf(str(body, "block"));
        if (block != null && block != 0 && block != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "block 只能是 0 或 1");
        }
        String status = str(body, "status");
        if (status != null && !status.isBlank() && !RULE_STATUSES.containsKey(status.trim().toUpperCase())) {
            throw new BusinessException(BizCode.FIELD_READONLY, "状态只支持 ENABLED / DISABLED");
        }
        if (create) {
            String requestId = requireText(body, "requestId");
            Map<String, Object> replay = findOne(
                    "SELECT * FROM wms_receive_tolerance WHERE request_id = ? AND deleted = 0 LIMIT 1", requestId);
            if (replay != null) {
                Map<String, Object> out = stringifyIds(replay);
                out.put("replayed", true);
                return out;
            }
            Long id = IdWorker.getId();
            String ruleNo = str(body, "ruleNo");
            if (ruleNo == null || ruleNo.isBlank()) {
                ruleNo = nextNo("TOL");
            }
            Integer dup = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_receive_tolerance WHERE rule_no = ? AND deleted = 0",
                    Integer.class, ruleNo);
            if (dup != null && dup > 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "规则编号已存在：" + ruleNo);
            }
            jdbcTemplate.update("""
                    INSERT INTO wms_receive_tolerance
                      (id, rule_no, rule_name, scope_type, sku_id, supplier_id, over_ratio, under_ratio,
                       block, status, remark, request_id, create_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, ruleNo, ruleName, scopeType, skuId, supplierId, overRatio, underRatio,
                    block == null ? 1 : block,
                    status == null || status.isBlank() ? "ENABLED" : status.trim().toUpperCase(),
                    str(body, "remark"), requestId, operator());
            Map<String, Object> out = one("SELECT * FROM wms_receive_tolerance WHERE id = ?", id);
            out.put("replayed", false);
            return out;
        }
        Long id = requireLong(body, "id", "修改容差规则需传 id");
        int n = jdbcTemplate.update("""
                UPDATE wms_receive_tolerance
                   SET rule_name = ?, scope_type = ?, sku_id = ?, supplier_id = ?, over_ratio = ?,
                       under_ratio = ?, block = ?, status = ?, remark = ?, update_by = ?
                 WHERE id = ? AND deleted = 0
                """, ruleName, scopeType, skuId, supplierId, overRatio, underRatio,
                block == null ? 1 : block,
                status == null || status.isBlank() ? "ENABLED" : status.trim().toUpperCase(),
                str(body, "remark"), operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.NOT_FOUND, "容差规则不存在：" + id);
        }
        Map<String, Object> out = one("SELECT * FROM wms_receive_tolerance WHERE id = ?", id);
        out.put("updated", n);
        return out;
    }

    /** 生效 / 失效（条件 UPDATE，保证并发只有一次成功） */
    public Map<String, Object> toleranceStatus(Long id, String status) {
        String target = status == null ? "" : status.trim().toUpperCase();
        if (!RULE_STATUSES.containsKey(target)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "状态只支持 ENABLED / DISABLED");
        }
        String from = "ENABLED".equals(target) ? "DISABLED" : "ENABLED";
        int n = jdbcTemplate.update(
                "UPDATE wms_receive_tolerance SET status = ?, update_by = ? WHERE id = ? AND deleted = 0 AND status = ?",
                target, operator(), id, from);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "规则不存在或已是「" + RULE_STATUSES.get(target) + "」状态");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("status", target);
        return out;
    }

    public Map<String, Object> toleranceRemove(Long id) {
        int n = jdbcTemplate.update(
                "UPDATE wms_receive_tolerance SET deleted = 1, update_by = ? WHERE id = ? AND deleted = 0",
                operator(), id);
        if (n != 1) {
            throw new BusinessException(BizCode.NOT_FOUND, "容差规则不存在：" + id);
        }
        return Map.of("id", String.valueOf(id), "removed", n);
    }

    // ==================== F-02 收货容差校验（决策落只追加日志） ====================

    /**
     * 收货容差校验：入参入库单行 + 本次实收数量，返回 allow/warn/block、差值、容差上下限、命中的规则。
     *
     * <p>预期数量与累计实收一律按入库单明细回显计算，**不接收前端改写**（双层只读）。
     * 规则优先级：SKU 规则 &gt; 供应商规则 &gt; 无规则（默认 0% 容差、默认拦截）。
     */
    public Map<String, Object> toleranceCheck(Map<String, Object> body) {
        String requestId = requireText(body, "requestId");
        Map<String, Object> replay = findOne(
                "SELECT * FROM wms_receive_tolerance_log WHERE request_id = ? LIMIT 1", requestId);
        if (replay != null) {
            return checkResult(replay, true);
        }
        Long itemId = requireLong(body, "itemId", "入库单明细ID不能为空");
        BigDecimal thisQty = dec(body, "receivedQty");
        if (thisQty == null || thisQty.signum() <= 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "本次实收数量必须大于 0");
        }
        Map<String, Object> line = requireItemLine(itemId);
        assertScope(line);

        BigDecimal expected = nz(line.get("expected_qty"));
        BigDecimal alreadyReceived = nz(line.get("received_qty"));
        BigDecimal totalReceived = alreadyReceived.add(thisQty);
        BigDecimal diff = totalReceived.subtract(expected);
        String direction = diff.signum() > 0 ? "OVER" : diff.signum() < 0 ? "SHORT" : "NONE";

        Map<String, Object> rule = resolveRule(toLong(line.get("sku_id")), toLong(line.get("supplier_id")));
        BigDecimal overRatio = rule == null ? BigDecimal.ZERO : nz(rule.get("over_ratio"));
        BigDecimal underRatio = rule == null ? BigDecimal.ZERO : nz(rule.get("under_ratio"));
        BigDecimal max = expected.multiply(BigDecimal.ONE.add(ratioPercent(overRatio))).setScale(3, RoundingMode.HALF_UP);
        BigDecimal min = expected.multiply(BigDecimal.ONE.subtract(ratioPercent(underRatio))).setScale(3, RoundingMode.HALF_UP);
        if (min.signum() < 0) {
            min = BigDecimal.ZERO.setScale(3, RoundingMode.HALF_UP);
        }
        // 无规则时默认拦截：没有配置容差就是 0% 容差，宁可拦住也不能把差异收进来
        boolean blockRule = rule == null || toLong(rule.get("block")) == null || toLong(rule.get("block")) == 1L;
        boolean overLimit = diff.signum() > 0 && totalReceived.compareTo(max) > 0;
        boolean underLimit = diff.signum() < 0 && totalReceived.compareTo(min) < 0;

        String decision;
        String reason;
        if (diff.signum() == 0) {
            decision = "ALLOW";
            reason = "累计实收等于预期数量，容差校验通过";
        } else if (overLimit || underLimit) {
            String kind = overLimit ? "超收" : "短收";
            if (blockRule) {
                decision = "BLOCK";
                reason = kind + "超出容差范围（可收 " + plain(min) + " ~ " + plain(max) + "，累计实收 "
                        + plain(totalReceived) + "），已拦截";
            } else {
                decision = "WARN";
                reason = kind + "超出容差范围（可收 " + plain(min) + " ~ " + plain(max) + "），规则配置为仅提示";
            }
        } else {
            decision = "WARN";
            reason = (diff.signum() > 0 ? "超收" : "短收") + "但仍在容差范围（可收 " + plain(min) + " ~ " + plain(max)
                    + "）内，提示放行";
        }

        Long id = IdWorker.getId();
        String logNo = nextNo("RTOL");
        jdbcTemplate.update("""
                INSERT INTO wms_receive_tolerance_log
                  (id, log_no, order_id, order_no, item_id, line_no, warehouse_id, owner_id, sku_id, supplier_id,
                   expected_qty, received_qty, total_received_qty, diff_qty, direction, tolerance_min, tolerance_max,
                   over_ratio, under_ratio, hit_rule_id, hit_rule_no, hit_scope_type, decision, block_hit, reason,
                   request_id, create_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, logNo, toLong(line.get("order_id")), line.get("order_no"), itemId, toLong(line.get("line_no")),
                toLong(line.get("warehouse_id")), toLong(line.get("owner_id")), toLong(line.get("sku_id")),
                toLong(line.get("supplier_id")), expected, thisQty, totalReceived, diff, direction, min, max,
                overRatio, underRatio,
                rule == null ? null : toLong(rule.get("id")),
                rule == null ? null : rule.get("rule_no"),
                rule == null ? "DEFAULT" : rule.get("scope_type"),
                decision, "BLOCK".equals(decision) ? 1 : 0, reason, requestId, operator());

        Map<String, Object> saved = one("SELECT * FROM wms_receive_tolerance_log WHERE id = ?", id);
        return checkResult(saved, false);
    }

    public Map<String, Object> toleranceLogPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "log_no", str(body, "logNo"), true);
        appendText(where, args, "decision", str(body, "decision"), false);
        appendText(where, args, "order_no", str(body, "orderNo"), true);
        if (lng(body, "orderId") != null) {
            where.append(" AND order_id = ? ");
            args.add(lng(body, "orderId"));
        }
        if (lng(body, "itemId") != null) {
            where.append(" AND item_id = ? ");
            args.add(lng(body, "itemId"));
        }
        appendWarehouseScope(where, args, "warehouse_id");
        appendOwnerScope(where, args, "owner_id");
        return page("SELECT COUNT(*) FROM wms_receive_tolerance_log" + where,
                "SELECT * FROM wms_receive_tolerance_log" + where + " ORDER BY id DESC", args, body);
    }

    // ==================== F-03 收货差异登记与处理闭环 ====================

    public Map<String, Object> diffRegister(Map<String, Object> body) {
        String requestId = requireText(body, "requestId");
        Map<String, Object> replay = findOne(
                "SELECT * FROM wms_receive_diff WHERE request_id = ? AND deleted = 0 LIMIT 1", requestId);
        if (replay != null) {
            Map<String, Object> out = stringifyIds(replay);
            out.put("replayed", true);
            return out;
        }
        Long itemId = requireLong(body, "itemId", "入库单明细ID不能为空");
        Map<String, Object> line = requireItemLine(itemId);
        assertScope(line);
        // 预期量与实收量按明细回显，前端传什么都不采纳
        BigDecimal expected = nz(line.get("expected_qty"));
        BigDecimal received = nz(line.get("received_qty"));
        BigDecimal diff = received.subtract(expected);
        if (diff.signum() == 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "实收与预期一致，无需登记收货差异");
        }
        Long id = IdWorker.getId();
        String diffNo = nextNo("RD");
        jdbcTemplate.update("""
                INSERT INTO wms_receive_diff
                  (id, diff_no, order_id, order_no, item_id, line_no, warehouse_id, owner_id, sku_id, supplier_id,
                   expected_qty, received_qty, diff_qty, direction, status, request_id, remark, create_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, ?, ?)
                """, id, diffNo, toLong(line.get("order_id")), line.get("order_no"), itemId,
                toLong(line.get("line_no")), toLong(line.get("warehouse_id")), toLong(line.get("owner_id")),
                toLong(line.get("sku_id")), toLong(line.get("supplier_id")),
                expected, received, diff.abs(), diff.signum() > 0 ? "OVER" : "SHORT",
                requestId, str(body, "remark"), operator());
        Map<String, Object> out = one("SELECT * FROM wms_receive_diff WHERE id = ?", id);
        out.put("replayed", false);
        return out;
    }

    public Map<String, Object> diffPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "diff_no", str(body, "diffNo"), true);
        appendText(where, args, "order_no", str(body, "orderNo"), true);
        appendText(where, args, "status", str(body, "status"), false);
        appendText(where, args, "direction", str(body, "direction"), false);
        if (lng(body, "orderId") != null) {
            where.append(" AND order_id = ? ");
            args.add(lng(body, "orderId"));
        }
        if (lng(body, "itemId") != null) {
            where.append(" AND item_id = ? ");
            args.add(lng(body, "itemId"));
        }
        if (lng(body, "warehouseId") != null) {
            where.append(" AND warehouse_id = ? ");
            args.add(lng(body, "warehouseId"));
        }
        appendWarehouseScope(where, args, "warehouse_id");
        appendOwnerScope(where, args, "owner_id");
        return page("SELECT COUNT(*) FROM wms_receive_diff" + where,
                "SELECT * FROM wms_receive_diff" + where + " ORDER BY id DESC", args, body);
    }

    /** 处理闭环：OPEN → HANDLED → CLOSED（OPEN 可一步闭环）；条件 UPDATE 保证并发只成功一次 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> diffHandle(Map<String, Object> body) {
        String requestId = requireText(body, "requestId");
        Long diffId = requireLong(body, "diffId", "差异单ID不能为空");
        String target = requireText(body, "status").toUpperCase();
        if (!DIFF_STATUSES.containsKey(target)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "处理状态只支持 HANDLED / CLOSED");
        }
        String handleRemark = requireText(body, "handleRemark");
        Map<String, Object> row = findOne("SELECT * FROM wms_receive_diff WHERE id = ? AND deleted = 0", diffId);
        if (row == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "收货差异单不存在：" + diffId);
        }
        if (requestId.equals(strOf(row.get("handle_request_id")))) {
            Map<String, Object> replay = stringifyIds(row);
            replay.put("replayed", true);
            return replay;
        }
        String current = strOf(row.get("status"));
        Map<String, String> allowed = DIFF_TRANSITIONS.get(current);
        if (allowed == null || !allowed.containsKey(target)) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "非法状态跃迁：" + DIFF_STATUSES.getOrDefault(current, current) + " → "
                            + DIFF_STATUSES.getOrDefault(target, target));
        }
        int n = jdbcTemplate.update("""
                UPDATE wms_receive_diff
                   SET status = ?, handler_by = ?, handle_remark = ?, handled_at = NOW(),
                       handle_request_id = ?, update_by = ?
                 WHERE id = ? AND deleted = 0 AND status = ?
                """, target, operator(), handleRemark, requestId, operator(), diffId, current);
        if (n != 1) {
            throw new BusinessException(BizCode.BIZ_FAIL, "差异单状态已变化，请刷新后重试");
        }
        Map<String, Object> out = one("SELECT * FROM wms_receive_diff WHERE id = ?", diffId);
        out.put("fromStatus", current);
        out.put("replayed", false);
        return out;
    }

    // ==================== F-04 上架执行与覆盖留痕 ====================

    /**
     * 上架执行（允许覆盖建议库位，但必须填覆盖原因）。
     *
     * <p>库存数量变动仍由 {@link WmsInboundBizService#putaway} 负责（MQ 事务消息 / Feign 回落，
     * 最终只经 InventoryCoreService 写流水）；本方法只做参数校验、覆盖原因强制校验与留痕。
     * 因此这里**不加事务**：上架链路自带事务边界，台账行在执行成功后才落，
     * 失败则不落留痕，用户重试会重新走一遍（requestId 幂等保证不会重复加库存）。
     */
    public Map<String, Object> overrideExecute(Map<String, Object> body) {
        String requestId = requireText(body, "requestId");
        Map<String, Object> replay = findOne(
                "SELECT * FROM wms_putaway_override_log WHERE request_id = ? AND deleted = 0 LIMIT 1", requestId);
        if (replay != null) {
            Map<String, Object> out = stringifyIds(replay);
            out.put("replayed", true);
            out.put("inventorySync", false);
            return out;
        }
        Long itemId = requireLong(body, "itemId", "入库单明细ID不能为空");
        Long actualLocationId = requireLong(body, "actualLocationId", "实际上架库位不能为空");
        Map<String, Object> line = requireItemLine(itemId);
        assertScope(line);
        Long orderId = toLong(line.get("order_id"));
        Long suggestedLocationId = toLong(line.get("location_id"));
        String reason = str(body, "overrideReason");
        boolean overridden = suggestedLocationId != null && !suggestedLocationId.equals(actualLocationId);
        if (overridden && (reason == null || reason.isBlank())) {
            throw new BusinessException(BizCode.FIELD_READONLY, "覆盖建议库位必须填写覆盖原因");
        }
        BigDecimal qty = dec(body, "qty");
        if (qty == null) {
            qty = nz(line.get("received_qty")).subtract(nz(line.get("putaway_qty")));
        }
        if (qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "该明细没有可上架数量（已收 "
                    + plain(nz(line.get("received_qty"))) + "，已上架 " + plain(nz(line.get("putaway_qty"))) + "）");
        }
        PutawayRequest req = new PutawayRequest();
        // 幂等键必须与本模块的 requestId 区分：上架链路自己也会在 wms_request_log 占位
        req.setRequestId(requestId + "-putaway");
        PutawayRequest.Item reqItem = new PutawayRequest.Item();
        reqItem.setItemId(itemId);
        reqItem.setLocationId(actualLocationId);
        reqItem.setPutawayQty(qty);
        req.setItems(List.of(reqItem));
        Map<String, Object> putawayResult = inboundBizService.putaway(orderId, req);

        Map<String, Object> task = findOne(
                "SELECT id, task_no FROM wms_putaway_task WHERE order_id = ? AND item_id = ? AND deleted = 0 "
                        + "ORDER BY id DESC LIMIT 1", orderId, itemId);
        Long id = IdWorker.getId();
        String logNo = nextNo("POVR");
        String taskNo = task == null ? null : strOf(task.get("task_no"));
        Long taskId = task == null ? null : toLong(task.get("id"));
        jdbcTemplate.update("""
                INSERT INTO wms_putaway_override_log
                  (id, log_no, task_id, task_no, order_id, order_no, item_id, sku_id, qty,
                   suggested_location_id, actual_location_id, override_reason, operator, request_id, create_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, id, logNo, taskId, taskNo, orderId, line.get("order_no"), itemId,
                toLong(line.get("sku_id")), qty, suggestedLocationId, actualLocationId,
                reason == null || reason.isBlank() ? "按建议库位上架，未发生覆盖" : reason.trim(),
                operator(), requestId, operator());

        Map<String, Object> out = one("SELECT * FROM wms_putaway_override_log WHERE id = ?", id);
        out.put("taskId", taskId == null ? null : String.valueOf(taskId));
        out.put("orderStatus", putawayResult.get("status"));
        out.put("putawayQty", putawayResult.get("putawayQty"));
        out.put("inventorySync", putawayResult.get("inventorySync"));
        out.put("overridden", overridden);
        out.put("replayed", false);
        return out;
    }

    public Map<String, Object> overridePage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "log_no", str(body, "logNo"), true);
        appendText(where, args, "task_no", str(body, "taskNo"), true);
        appendText(where, args, "order_no", str(body, "orderNo"), true);
        appendText(where, args, "operator", str(body, "operator"), true);
        if (lng(body, "orderId") != null) {
            where.append(" AND order_id = ? ");
            args.add(lng(body, "orderId"));
        }
        if (lng(body, "itemId") != null) {
            where.append(" AND item_id = ? ");
            args.add(lng(body, "itemId"));
        }
        if (lng(body, "warehouseId") != null) {
            // 留痕表不冗余仓库列，按入库单归属仓库过滤（下同）
            where.append(" AND order_id IN (SELECT id FROM wms_inbound_order WHERE warehouse_id = ?) ");
            args.add(lng(body, "warehouseId"));
        }
        Set<Long> allowedWarehouses = warehouseScopeGuard.allowedOrNull();
        if (allowedWarehouses != null) {
            if (allowedWarehouses.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND order_id IN (SELECT id FROM wms_inbound_order WHERE warehouse_id IN (")
                        .append(placeholders(allowedWarehouses.size())).append(")) ");
                args.addAll(allowedWarehouses);
            }
        }
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        if (allowedOwners != null) {
            if (allowedOwners.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND order_id IN (SELECT id FROM wms_inbound_order WHERE owner_id IN (")
                        .append(placeholders(allowedOwners.size())).append(")) ");
                args.addAll(allowedOwners);
            }
        }
        return page("SELECT COUNT(*) FROM wms_putaway_override_log" + where,
                "SELECT * FROM wms_putaway_override_log" + where + " ORDER BY id DESC", args, body);
    }

    // ==================== F-05 汇总看板 ====================

    /**
     * 按仓库 / 时间窗统计：超收次数、短收次数、拦截次数、未闭环差异数、上架覆盖率。
     *
     * <p>上架覆盖率 = 按建议库位上架的任务数 / 实际上架任务数（1 - 覆盖占比），百分比保留 2 位。
     */
    public Map<String, Object> statsSummary(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        }
        Integer days = intOf(body.get("days"));
        String since = days == null || days <= 0 ? null : days + " DAY";

        StringBuilder diffWhere = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> diffArgs = new ArrayList<>();
        if (warehouseId != null) {
            diffWhere.append(" AND warehouse_id = ? ");
            diffArgs.add(warehouseId);
        }
        if (since != null) {
            diffWhere.append(" AND create_time >= DATE_SUB(NOW(), INTERVAL ").append(days).append(" DAY) ");
        }
        appendOwnerScope(diffWhere, diffArgs, "owner_id");

        int overCount = count("SELECT COUNT(*) FROM wms_receive_diff" + diffWhere + " AND direction = 'OVER'",
                diffArgs.toArray());
        int shortCount = count("SELECT COUNT(*) FROM wms_receive_diff" + diffWhere + " AND direction = 'SHORT'",
                diffArgs.toArray());
        int openDiffCount = count("SELECT COUNT(*) FROM wms_receive_diff" + diffWhere + " AND status <> 'CLOSED'",
                diffArgs.toArray());
        int diffTotal = count("SELECT COUNT(*) FROM wms_receive_diff" + diffWhere, diffArgs.toArray());

        StringBuilder logWhere = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> logArgs = new ArrayList<>();
        if (warehouseId != null) {
            logWhere.append(" AND warehouse_id = ? ");
            logArgs.add(warehouseId);
        }
        if (since != null) {
            logWhere.append(" AND operated_at >= DATE_SUB(NOW(), INTERVAL ").append(days).append(" DAY) ");
        }
        appendOwnerScope(logWhere, logArgs, "owner_id");
        int blockCount = count("SELECT COUNT(*) FROM wms_receive_tolerance_log" + logWhere + " AND decision = 'BLOCK'",
                logArgs.toArray());
        int warnCount = count("SELECT COUNT(*) FROM wms_receive_tolerance_log" + logWhere + " AND decision = 'WARN'",
                logArgs.toArray());
        int checkTotal = count("SELECT COUNT(*) FROM wms_receive_tolerance_log" + logWhere, logArgs.toArray());

        StringBuilder taskWhere = new StringBuilder(" WHERE t.deleted = 0 AND o.deleted = 0 ");
        List<Object> taskArgs = new ArrayList<>();
        if (warehouseId != null) {
            taskWhere.append(" AND o.warehouse_id = ? ");
            taskArgs.add(warehouseId);
        }
        if (since != null) {
            taskWhere.append(" AND t.create_time >= DATE_SUB(NOW(), INTERVAL ").append(days).append(" DAY) ");
        }
        appendOwnerScope(taskWhere, taskArgs, "o.owner_id");
        int putawayTotal = count("SELECT COUNT(*) FROM wms_putaway_task t JOIN wms_inbound_order o ON o.id = t.order_id"
                + taskWhere, taskArgs.toArray());

        StringBuilder overrideWhere = new StringBuilder(" WHERE l.deleted = 0 AND o.deleted = 0 ");
        List<Object> overrideArgs = new ArrayList<>();
        if (warehouseId != null) {
            overrideWhere.append(" AND o.warehouse_id = ? ");
            overrideArgs.add(warehouseId);
        }
        if (since != null) {
            overrideWhere.append(" AND l.operated_at >= DATE_SUB(NOW(), INTERVAL ").append(days).append(" DAY) ");
        }
        appendOwnerScope(overrideWhere, overrideArgs, "o.owner_id");
        int overrideCount = count("SELECT COUNT(*) FROM wms_putaway_override_log l "
                + "JOIN wms_inbound_order o ON o.id = l.order_id" + overrideWhere, overrideArgs.toArray());
        int followedCount = Math.max(putawayTotal - overrideCount, 0);
        BigDecimal coverageRate = putawayTotal == 0 ? BigDecimal.ZERO
                : BigDecimal.valueOf(followedCount * 100.0 / putawayTotal).setScale(2, RoundingMode.HALF_UP);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("warehouseId", warehouseId == null ? null : String.valueOf(warehouseId));
        out.put("days", days == null ? 0 : days);
        out.put("overCount", overCount);
        out.put("shortCount", shortCount);
        out.put("diffTotal", diffTotal);
        out.put("openDiffCount", openDiffCount);
        out.put("blockCount", blockCount);
        out.put("warnCount", warnCount);
        out.put("checkTotal", checkTotal);
        out.put("putawayTotal", putawayTotal);
        out.put("overrideCount", overrideCount);
        out.put("followedCount", followedCount);
        out.put("coverageRate", coverageRate);
        out.put("byDirection", stringifyIds(rows(
                "SELECT direction, COUNT(*) AS cnt FROM wms_receive_diff" + diffWhere + " GROUP BY direction",
                diffArgs.toArray())));
        return out;
    }

    // ==================== 内部工具 ====================

    /** 入库单明细 + 主单关键属性（预期/实收/建议库位一律以库内数据为准） */
    private Map<String, Object> requireItemLine(Long itemId) {
        Map<String, Object> line = findOne("""
                SELECT i.id, i.order_id, i.line_no, i.sku_id, i.expected_qty, i.received_qty, i.putaway_qty,
                       i.location_id, i.status AS item_status,
                       o.order_no, o.warehouse_id, o.owner_id, o.supplier_id, o.status AS order_status
                  FROM wms_inbound_order_item i
                  JOIN wms_inbound_order o ON o.id = i.order_id
                 WHERE i.id = ? AND i.deleted = 0 AND o.deleted = 0
                """, itemId);
        if (line == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "入库单明细不存在：" + itemId);
        }
        return line;
    }

    /**
     * 容差规则解析（设计 §6.1 冻结口径）：SKU 与供应商规则同时命中时**更严格者生效**，
     * 先比 {@code block}（拦截优先），再比 {@code over_ratio + under_ratio}（容差更小者优先）。
     * 失效规则不参与命中；无命中返回 null → 默认 0%/0% 且 block=1。
     */
    private Map<String, Object> resolveRule(Long skuId, Long supplierId) {
        List<Map<String, Object>> candidates = new ArrayList<>();
        if (skuId != null) {
            Map<String, Object> bySku = findOne(
                    "SELECT * FROM wms_receive_tolerance WHERE deleted = 0 AND status = 'ENABLED' "
                            + "AND scope_type = 'SKU' AND sku_id = ? ORDER BY id DESC LIMIT 1", skuId);
            if (bySku != null) {
                candidates.add(bySku);
            }
        }
        if (supplierId != null) {
            Map<String, Object> bySupplier = findOne(
                    "SELECT * FROM wms_receive_tolerance WHERE deleted = 0 AND status = 'ENABLED' "
                            + "AND scope_type = 'SUPPLIER' AND supplier_id = ? ORDER BY id DESC LIMIT 1", supplierId);
            if (bySupplier != null) {
                candidates.add(bySupplier);
            }
        }
        if (candidates.isEmpty()) {
            return null;
        }
        candidates.sort((a, b) -> {
            int ba = toLong(a.get("block")) == 1L ? 1 : 0;
            int bb = toLong(b.get("block")) == 1L ? 1 : 0;
            if (ba != bb) {
                return bb - ba;
            }
            BigDecimal sa = nz(a.get("over_ratio")).add(nz(a.get("under_ratio")));
            BigDecimal sb = nz(b.get("over_ratio")).add(nz(b.get("under_ratio")));
            int c = sa.compareTo(sb);
            if (c != 0) {
                return c;
            }
            return String.valueOf(a.get("ruleNo") == null ? a.get("rule_no") : a.get("ruleNo"))
                    .compareTo(String.valueOf(b.get("ruleNo") == null ? b.get("rule_no") : b.get("ruleNo")));
        });
        return candidates.get(0);
    }

    private Map<String, Object> checkResult(Map<String, Object> row, boolean replayed) {
        Map<String, Object> out = stringifyIds(row);
        String decision = strOf(row.get("decision"));
        out.put("allow", !"BLOCK".equals(decision));
        out.put("warn", "WARN".equals(decision));
        out.put("block", "BLOCK".equals(decision));
        out.put("decisionLabel", DECISIONS.getOrDefault(decision, decision));
        out.put("replayed", replayed);
        return out;
    }

    private void assertScope(Map<String, Object> line) {
        Long ownerId = toLong(line.get("owner_id"));
        Long warehouseId = toLong(line.get("warehouse_id"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
    }

    private void appendOwnerScope(StringBuilder where, List<Object> args, String column) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) {
            return;
        }
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(column).append(" IN (").append(placeholders(allowed.size())).append(") ");
        args.addAll(allowed);
    }

    private void appendWarehouseScope(StringBuilder where, List<Object> args, String column) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) {
            return;
        }
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(column).append(" IN (").append(placeholders(allowed.size())).append(") ");
        args.addAll(allowed);
    }

    private static String placeholders(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('?');
        }
        return sb.toString();
    }

    private Map<String, Object> page(String countSql, String querySql, List<Object> args, Map<String, Object> body) {
        Integer total = jdbcTemplate.queryForObject(countSql, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(querySql + " LIMIT ? OFFSET ?", pageArgs.toArray())) {
            records.add(stringifyIds(r));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum(body));
        out.put("pageSize", pageSize(body));
        return out;
    }

    private Map<String, Object> one(String sql, Object... args) {
        Map<String, Object> row = findOne(sql, args);
        return row == null ? null : stringifyIds(row);
    }

    private Map<String, Object> findOne(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbcTemplate.queryForList(sql, args);
    }

    private int count(String sql, Object[] args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** 列名 snake_case → camelCase，且 id / *_id 一律字符串化：前端 JS 大整数会丢精度，MySQL BIGINT 已超 2^53 */
    private static Map<String, Object> stringifyIds(Map<String, Object> src) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : src.entrySet()) {
            String k = camel(e.getKey());
            Object v = e.getValue();
            out.put(k, v != null && ("id".equals(k) || k.endsWith("Id")) ? String.valueOf(v) : v);
        }
        return out;
    }

    private static String camel(String name) {
        if (name == null || name.indexOf('_') < 0) {
            return name;
        }
        StringBuilder sb = new StringBuilder(name.length());
        boolean upper = false;
        for (char c : name.toCharArray()) {
            if (c == '_') {
                upper = true;
            } else {
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            }
        }
        return sb.toString();
    }

    private static List<Map<String, Object>> stringifyIds(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(stringifyIds(r));
        }
        return out;
    }

    private static void appendText(StringBuilder where, List<Object> args, String column, String value, boolean like) {
        if (value == null || value.isBlank()) {
            return;
        }
        if (like) {
            where.append(" AND ").append(column).append(" LIKE ? ");
            args.add("%" + value.trim() + "%");
        } else {
            where.append(" AND ").append(column).append(" = ? ");
            args.add(value.trim());
        }
    }

    private static int pageNum(Map<String, Object> body) {
        Integer n = intOf(body.get("pageNum"));
        return n == null || n < 1 ? 1 : n;
    }

    private static int pageSize(Map<String, Object> body) {
        Integer n = intOf(body.get("pageSize"));
        return n == null || n < 1 ? 20 : Math.min(n, 200);
    }

    private static String nextNo(String prefix) {
        return prefix + "-" + LocalDateTime.now().format(NO_FMT)
                + "-" + String.format("%04d", Math.abs(IdWorker.getId() % 10000));
    }

    private static BigDecimal ratioPercent(BigDecimal ratio) {
        return nz(ratio).movePointLeft(2);
    }

    private static BigDecimal nz(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        if (o instanceof BigDecimal b) {
            return b;
        }
        return new BigDecimal(String.valueOf(o));
    }

    private static String plain(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    private static BigDecimal ratio(Map<String, Object> body, String key) {
        BigDecimal v = dec(body, key);
        if (v == null) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        if (v.signum() < 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "容差百分比不能为负数");
        }
        if (v.compareTo(new BigDecimal("100")) > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "容差百分比不能超过 100");
        }
        return v.setScale(4, RoundingMode.HALF_UP);
    }

    private static BigDecimal dec(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.FIELD_READONLY, key + " 必须是数字");
        }
    }

    private static Integer intOf(Object o) {
        if (o == null || String.valueOf(o).isBlank()) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static Long toLong(Object o) {
        if (o == null) {
            return null;
        }
        if (o instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(o).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static Long lng(Map<String, Object> body, String key) {
        return toLong(body.get(key));
    }

    private static Long requireLong(Map<String, Object> body, String key, String msg) {
        Long v = lng(body, key);
        if (v == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, msg);
        }
        return v;
    }

    private static String str(Map<String, Object> body, String key) {
        return strOf(body.get(key));
    }

    private static String strOf(Object v) {
        return v == null ? null : String.valueOf(v).trim();
    }

    private static String requireText(Map<String, Object> body, String key) {
        String v = str(body, key);
        if (v == null || v.isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, key + " 不能为空");
        }
        return v;
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }
}
