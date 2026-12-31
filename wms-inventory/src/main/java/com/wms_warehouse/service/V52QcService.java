package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.client.FlowClient;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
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
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * V5.2 质检深化：质检单主线（创建/抽样/判定/关闭）、来料冻结与放行、出库拦截、让步接收审批、
 * 抽样规则与检验项目管理、免检规则与留痕、报告与追溯。
 *
 * <p>数据源约定：质检表在主库 wms_warehouse，本服务**不加 @DS、不加 @Transactional**
 * （库存写入要经 {@link InventoryCoreService} 的 @DS("inv") 独立事务，外层一旦包事务会把连接钉在主库——
 * 见 dev-doc 速查 #27 跨库事务禁令）。读库存用 {@code wms_inventory.wms_inventory} 显式 schema。
 *
 * <p>冻结口径：不复用 wms_qc_hold（其唯一键「一批次一类型一条」不允许同批次反复开单），
 * 由 {@code wms_qc_order.lock_state/lock_inv_id/locked_qty} 记账，
 * 冻结/解冻固定 {@code lockType="QC_HOLD", holdRef=qcNo}，解冻数量恒取记录值，不按当前可用量重算。
 */
@Service
public class V52QcService {

    private static final String FLOW_CODE = "wms_qc_concession";
    private static final String HOLD_TYPE = "QC_HOLD";
    private static final List<String> SOURCE_TYPES = List.of("INCOMING", "OUTGOING", "RETURN", "MANUAL");
    private static final Set<String> JUDGEMENTS = Set.of("PASS", "FAIL", "CONCESSION");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    @Autowired
    private WmsIdempotentService idempotentService;

    @Autowired
    private FlowClient flowClient;

    // ==================== F-01 meta ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("sourceTypes", List.of(
                Map.of("value", "INCOMING", "label", "来料质检"),
                Map.of("value", "OUTGOING", "label", "出库质检"),
                Map.of("value", "RETURN", "label", "退货质检"),
                Map.of("value", "MANUAL", "label", "手工送检")));
        enums.put("statuses", List.of("CREATED", "SAMPLING", "JUDGED", "CLOSED"));
        enums.put("judgements", List.of("PASS", "FAIL", "CONCESSION"));
        enums.put("lockStates", List.of("NONE", "LOCKED", "RELEASED"));
        out.put("enums", enums);

        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name, status FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowed != null) {
            owners.removeIf(o -> !allowed.contains(Long.valueOf(String.valueOf(o.get("id")))));
        }
        out.put("owners", owners);
        out.put("warehouses", rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id"));
        out.put("skus", rows("SELECT id, sku_code, sku_name, category_id, temp_zone FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("locations", rows("SELECT id, location_code, warehouse_id, temp_zone FROM wms_location WHERE deleted = 0 ORDER BY id"));
        out.put("suppliers", rows("SELECT id, supplier_code, supplier_name, status FROM wms_supplier WHERE deleted = 0 ORDER BY id"));
        out.put("rules", rows("SELECT id, rule_code, rule_name, apply_category_id, aql_level, sample_ratio, sample_table, enabled FROM wms_qc_sampling_rule WHERE deleted = 0 ORDER BY id"));
        out.put("items", rows("SELECT id, item_code, item_name, apply_category_id, inspect_method, standard, required, enabled FROM wms_qc_inspect_item WHERE deleted = 0 ORDER BY id"));
        out.put("exemptions", rows("SELECT id, exemption_type, ref_id, ref_name, reason, enabled FROM wms_qc_exemption WHERE deleted = 0 ORDER BY id"));
        return out;
    }

    // ==================== F-07 / F-08 / F-14 质检单创建 ====================

    public Map<String, Object> create(Map<String, Object> body) {
        final Long ownerId = lng(body, "ownerId");
        final Long warehouseId = lng(body, "warehouseId");
        final Long skuId = lng(body, "skuId");
        final BigDecimal qty = dec(body, "qty");
        if (ownerId == null || warehouseId == null || skuId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/warehouseId/skuId 必填");
        }
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        }
        final String sourceType = StringUtils.hasText(str(body, "sourceType")) ? str(body, "sourceType") : "MANUAL";
        if (!SOURCE_TYPES.contains(sourceType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "sourceType 仅支持 INCOMING/OUTGOING/RETURN/MANUAL");
        }
        final String batchNo = str(body, "batchNo") == null ? "" : str(body, "batchNo");
        final String sourceNo = str(body, "sourceNo");
        final Long supplierId = lng(body, "supplierId");
        final boolean freeze = boolOf(body.get("freeze"));
        final String remark = str(body, "remark");
        ownerScopeGuard.assertOwnerAllowed(ownerId);

        final String reqId = str(body, "requestId");
        return idempotent(reqId, "QC_CREATE", () -> {
            if (count("SELECT COUNT(*) FROM wms_warehouse WHERE id = ? AND deleted = 0", warehouseId) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "仓库不存在：" + warehouseId);
            }
            Map<String, Object> sku = one("SELECT id, category_id, temp_zone FROM wms_sku WHERE id = ? AND deleted = 0", skuId);
            if (sku == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
            }
            if (supplierId != null) {
                Map<String, Object> sup = one("SELECT id, status FROM wms_supplier WHERE id = ? AND deleted = 0", supplierId);
                if (sup == null) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "供应商不存在：" + supplierId);
                }
                if (intOf(sup.get("status")) != 1) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "供应商已停用，不可作为来料质检的供应商");
                }
            }
            Long categoryId = sku.get("category_id") == null ? 0L : Long.valueOf(String.valueOf(sku.get("category_id")));

            // 免检规则：SKU 优先于供应商
            Map<String, Object> exemptRule = null;
            Map<String, Object> bySku = one("SELECT id, exemption_type, ref_id, reason FROM wms_qc_exemption "
                    + "WHERE deleted = 0 AND enabled = 1 AND exemption_type = 'SKU' AND ref_id = ? ORDER BY id LIMIT 1", skuId);
            if (bySku != null) {
                exemptRule = bySku;
            } else if (supplierId != null) {
                Map<String, Object> bySup = one("SELECT id, exemption_type, ref_id, reason FROM wms_qc_exemption "
                        + "WHERE deleted = 0 AND enabled = 1 AND exemption_type = 'SUPPLIER' AND ref_id = ? ORDER BY id LIMIT 1", supplierId);
                exemptRule = bySup;
            }

            long id = IdWorker.getId();
            String qcNo = nextNo("QC", "wms_qc_order", "qc_no");
            String op = operator();
            boolean exempt = exemptRule != null;

            // 抽样规则：品类精确优先 → 默认规则(0)
            Map<String, Object> rule = one("SELECT id, rule_code, sample_ratio, sample_table, aql_level FROM wms_qc_sampling_rule "
                    + "WHERE deleted = 0 AND enabled = 1 AND apply_category_id = ? ORDER BY id LIMIT 1", categoryId);
            if (rule == null) {
                rule = one("SELECT id, rule_code, sample_ratio, sample_table, aql_level FROM wms_qc_sampling_rule "
                        + "WHERE deleted = 0 AND enabled = 1 AND apply_category_id = 0 ORDER BY id LIMIT 1");
            }
            BigDecimal sampleQty = exempt ? BigDecimal.ZERO : calcSampleQty(rule, qty);

            jdbcTemplate.update("""
                    INSERT INTO wms_qc_order
                        (id, qc_no, owner_id, warehouse_id, sku_id, batch_no, qty, source_type, source_no, supplier_id,
                         rule_id, rule_code, sample_qty, status, judgement, exempt, exempt_rule_id, lock_state,
                         locked_qty, outbound_block, judged_by, judged_at, remark, request_id, create_by, update_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NONE', 0, 0, ?, ?, ?, ?, ?, ?)
                    """, id, qcNo, ownerId, warehouseId, skuId, batchNo, qty, sourceType, sourceNo, supplierId,
                    rule == null ? null : rule.get("id"), rule == null ? null : rule.get("rule_code"), sampleQty,
                    exempt ? "JUDGED" : "CREATED", exempt ? "PASS" : null, exempt ? 1 : 0,
                    exemptRule == null ? null : exemptRule.get("id"),
                    exempt ? op : null, exempt ? now() : null, remark, reqId, op, op);

            if (exempt) {
                jdbcTemplate.update("""
                        INSERT INTO wms_qc_exempt_log (id, qc_order_id, qc_no, rule_id, rule_type, ref_id, reason, operator)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """, IdWorker.getId(), id, qcNo, exemptRule.get("id"), exemptRule.get("exemption_type"),
                        exemptRule.get("ref_id"), exemptRule.get("reason"), op);
            }

            BigDecimal lockedQty = BigDecimal.ZERO;
            Long lockInvId = null;
            String lockState = "NONE";
            if (freeze && !exempt) {
                List<Map<String, Object>> invs = jdbcTemplate.queryForList("""
                        SELECT id, qty_available FROM wms_inventory.wms_inventory
                        WHERE deleted = 0 AND owner_id = ? AND warehouse_id = ? AND sku_id = ? AND batch_no = ?
                          AND qty_available > 0
                        ORDER BY qty_available DESC LIMIT 1
                        """, ownerId, warehouseId, skuId, batchNo);
                if (invs.isEmpty()) {
                    jdbcTemplate.update("DELETE FROM wms_qc_order WHERE id = ?", id);
                    throw new BusinessException(BizCode.BIZ_FAIL, "未找到可冻结库存（货主/仓库/SKU/批次），无法冻结送检批次");
                }
                lockInvId = Long.valueOf(String.valueOf(invs.get(0).get("id")));
                BigDecimal available = (BigDecimal) invs.get(0).get("qty_available");
                lockedQty = available.compareTo(qty) < 0 ? available : qty;
                try {
                    inventoryCoreService.lock(lockInvId, lockedQty, HOLD_TYPE, qcNo);
                } catch (RuntimeException e) {
                    jdbcTemplate.update("DELETE FROM wms_qc_order WHERE id = ?", id);
                    throw e;
                }
                jdbcTemplate.update("UPDATE wms_qc_order SET lock_state = 'LOCKED', lock_inv_id = ?, locked_qty = ? WHERE id = ?",
                        lockInvId, lockedQty, id);
                lockState = "LOCKED";
            }

            return result(id, qcNo, exempt ? "JUDGED" : "CREATED", exempt ? "PASS" : null, exempt ? 1 : 0,
                    sampleQty, rule == null ? null : rule.get("rule_code"), lockState, lockedQty, lockInvId);
        });
    }

    // ==================== F-11 抽样录入 ====================

    public Map<String, Object> sample(Map<String, Object> body) {
        final String qcNo = req(body, "qcNo", "质检单号");
        final Map<String, Object> order = requireOrder(qcNo);
        final Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        final String reqId = str(body, "requestId");
        final String inspector = str(body, "inspector");
        // 幂等重放必须先于状态守卫：重放请求到来时订单已是 SAMPLING，若先查状态会把重放误判为非法跃迁
        return idempotent(reqId, "QC_SAMPLE", () -> {
            if (!"CREATED".equals(String.valueOf(order.get("status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许抽样：" + order.get("status"));
            }
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> items = body.get("items") instanceof List ? (List<Map<String, Object>>) body.get("items") : null;
            if (items == null || items.isEmpty()) {
                throw new BusinessException(BizCode.BIZ_FAIL, "items 不能为空（至少录入一个检验项结果）");
            }
            Long categoryId = 0L;
            Map<String, Object> sku = one("SELECT category_id FROM wms_sku WHERE id = ?", order.get("sku_id"));
            if (sku != null && sku.get("category_id") != null) {
                categoryId = Long.valueOf(String.valueOf(sku.get("category_id")));
            }
            // 必检项校验
            List<Map<String, Object>> mustItems = rows("SELECT item_code, item_name FROM wms_qc_inspect_item "
                    + "WHERE deleted = 0 AND enabled = 1 AND required = 1 AND (apply_category_id = 0 OR apply_category_id = ?)", categoryId);
            List<String> provided = new ArrayList<>();
            for (Map<String, Object> it : items) {
                String code = str(it, "itemCode");
                if (!StringUtils.hasText(code)) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "检验项编码 itemCode 必填");
                }
                provided.add(code);
            }
            for (Map<String, Object> mi : mustItems) {
                String code = String.valueOf(mi.get("itemCode"));
                if (!provided.contains(code)) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "必检项缺失：" + mi.get("itemName") + "(" + code + ")");
                }
            }
            BigDecimal sampleQty = (BigDecimal) order.get("sample_qty");
            // 先把全部检验项校验并组装好（存在性 / 不合格数 / 结论一致性），
            // 全部合法后才做条件 UPDATE + 落库：否则第三项非法时订单已被推到 SAMPLING，留下无可判定明细的半成品
            List<Map<String, Object>> prepared = new ArrayList<>();
            for (Map<String, Object> it : items) {
                prepared.add(prepareItem(it, sampleQty));
            }
            int n = jdbcTemplate.update("UPDATE wms_qc_order SET status = 'SAMPLING', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status = 'CREATED' AND deleted = 0", operator(), qcId);
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "状态跃迁被拒：CREATED → SAMPLING");
            }
            jdbcTemplate.update("DELETE FROM wms_qc_item WHERE qc_order_id = ?", qcId);
            for (Map<String, Object> p : prepared) {
                jdbcTemplate.update("""
                        INSERT INTO wms_qc_item (id, qc_order_id, qc_no, item_code, item_name, standard, sample_qty, defect_qty,
                                                 result, remark, create_by, update_by)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """, IdWorker.getId(), qcId, qcNo, p.get("itemCode"), p.get("itemName"), p.get("standard"),
                        p.get("sampleQty"), p.get("defectQty"), p.get("result"), p.get("remark"),
                        operator(), operator());
            }
            if (StringUtils.hasText(inspector)) {
                jdbcTemplate.update("UPDATE wms_qc_order SET inspector = ? WHERE id = ?", inspector, qcId);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("qcNo", qcNo);
            out.put("status", "SAMPLING");
            out.put("itemCount", items.size());
            out.put("unqualifiedCount", count("SELECT COUNT(*) FROM wms_qc_item WHERE qc_order_id = ? AND deleted = 0 AND result = 'UNQUALIFIED'", qcId));
            out.put("sampleQty", plain(sampleQty));
            return out;
        });
    }

    // ==================== F-07 / F-08 / F-09 判定 ====================

    public Map<String, Object> judge(Map<String, Object> body) {
        final String qcNo = req(body, "qcNo", "质检单号");
        final String judgement = req(body, "judgement", "判定");
        if ("CONCESSION".equals(judgement)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "让步接收必须走让步申请与审批，不可直接判定为 CONCESSION");
        }
        if (!"PASS".equals(judgement) && !"FAIL".equals(judgement)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "judgement 仅支持 PASS/FAIL");
        }
        final Map<String, Object> order = requireOrder(qcNo);
        final Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        final String reqId = str(body, "requestId");
        final String note = str(body, "note");
        final String inspector = str(body, "inspector");
        // 幂等重放先于状态守卫：重放时订单已是 JUDGED
        return idempotent(reqId, "QC_JUDGE", () -> {
            if (!"SAMPLING".equals(String.valueOf(order.get("status")))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许判定：" + order.get("status"));
            }
            Integer unqualified = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_qc_item WHERE qc_order_id = ? AND deleted = 0 AND result = 'UNQUALIFIED'", Integer.class, qcId);
            Integer total = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_qc_item WHERE qc_order_id = ? AND deleted = 0", Integer.class, qcId);
            if (total == null || total == 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "尚未录入检验项结果，不能判定");
            }
            if (unqualified != null && unqualified > 0 && !"FAIL".equals(judgement)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "存在不合格检验项（" + unqualified + " 项），只能判定 FAIL");
            }
            if ((unqualified == null || unqualified == 0) && "FAIL".equals(judgement)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "检验项全部合格，不能判定 FAIL");
            }
            boolean locked = "LOCKED".equals(String.valueOf(order.get("lock_state")));
            Long lockInvId = order.get("lock_inv_id") == null ? null : Long.valueOf(String.valueOf(order.get("lock_inv_id")));
            BigDecimal lockedQty = order.get("locked_qty") == null ? BigDecimal.ZERO : (BigDecimal) order.get("locked_qty");
            boolean unlock = "PASS".equals(judgement) && locked && lockInvId != null;
            if (unlock) {
                inventoryCoreService.unlock(lockInvId, lockedQty, HOLD_TYPE, qcNo);
            }
            boolean blockOutbound = "FAIL".equals(judgement) && "OUTGOING".equals(String.valueOf(order.get("source_type")));
            StringBuilder set = new StringBuilder("status = 'JUDGED', judgement = ?, judged_by = ?, judged_at = NOW(), update_by = ?, update_time = NOW() ");
            List<Object> args = new ArrayList<>();
            args.add(judgement);
            args.add(operator());
            args.add(operator());
            if (note != null) {
                set.append(", inspection_note = ? ");
                args.add(note);
            }
            if (StringUtils.hasText(inspector)) {
                set.append(", inspector = ? ");
                args.add(inspector);
            }
            if (unlock) {
                set.append(", lock_state = 'RELEASED' ");
            }
            if (blockOutbound) {
                set.append(", outbound_block = 1 ");
            }
            args.add(qcId);
            int n = jdbcTemplate.update("UPDATE wms_qc_order SET " + set + " WHERE id = ? AND status = 'SAMPLING' AND deleted = 0",
                    args.toArray());
            if (n != 1) {
                if (unlock) {
                    inventoryCoreService.lock(lockInvId, lockedQty, HOLD_TYPE, qcNo);
                }
                throw new BusinessException(BizCode.FIELD_READONLY, "状态跃迁被拒：SAMPLING → JUDGED");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("qcNo", qcNo);
            out.put("status", "JUDGED");
            out.put("judgement", judgement);
            out.put("lockState", unlock ? "RELEASED" : order.get("lock_state"));
            out.put("outboundBlock", blockOutbound ? 1 : intOf(order.get("outbound_block")));
            return out;
        });
    }

    // ==================== F-07 关闭 ====================

    public Map<String, Object> close(Map<String, Object> body) {
        final String qcNo = req(body, "qcNo", "质检单号");
        final Map<String, Object> order = requireOrder(qcNo);
        final Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        if (!"JUDGED".equals(String.valueOf(order.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许关闭：" + order.get("status"));
        }
        Integer pending = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_qc_concession "
                + "WHERE qc_order_id = ? AND deleted = 0 AND approve_status IN ('0','1')", Integer.class, qcId);
        if (pending != null && pending > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "存在未审批完成的让步申请，不能关闭质检单");
        }
        final String closeReason = str(body, "closeReason");
        int n = jdbcTemplate.update("UPDATE wms_qc_order SET status = 'CLOSED', close_reason = ?, update_by = ?, "
                + "update_time = NOW() WHERE id = ? AND status = 'JUDGED' AND deleted = 0", closeReason, operator(), qcId);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "状态跃迁被拒：JUDGED → CLOSED");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("qcNo", qcNo);
        out.put("status", "CLOSED");
        return out;
    }

    // ==================== F-09 出库拦截解除 ====================

    public Map<String, Object> outboundRelease(Map<String, Object> body) {
        final String qcNo = req(body, "qcNo", "质检单号");
        final Map<String, Object> order = requireOrder(qcNo);
        final Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        if (intOf(order.get("outbound_block")) != 1) {
            throw new BusinessException(BizCode.BIZ_FAIL, "当前质检单没有出库拦截标记，无需解除");
        }
        int n = jdbcTemplate.update("UPDATE wms_qc_order SET outbound_block = 0, outbound_release_by = ?, "
                + "outbound_release_at = NOW(), update_by = ?, update_time = NOW() "
                + "WHERE id = ? AND outbound_block = 1 AND deleted = 0", operator(), operator(), qcId);
        if (n != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "出库拦截标记已被其他操作处理");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("qcNo", qcNo);
        out.put("outboundBlock", 0);
        out.put("releasedBy", operator());
        out.put("releasedAt", now());
        return out;
    }

    // ==================== F-12 让步接收 ====================

    public Map<String, Object> concessionApply(Map<String, Object> body) {
        final String qcNo = req(body, "qcNo", "质检单号");
        final String reason = req(body, "reason", "让步理由");
        final String customerAgreeBy = str(body, "customerAgreeBy");
        final Map<String, Object> order = requireOrder(qcNo);
        final Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        final String reqId = str(body, "requestId");
        // 幂等重放先于「有效让步 / 单据状态」守卫：重放时让步单已存在且仍有效
        return idempotent(reqId, "QC_CONCESSION_APPLY", () -> {
            if (!"JUDGED".equals(String.valueOf(order.get("status"))) || !"FAIL".equals(String.valueOf(order.get("judgement")))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "仅「已判定不合格(FAIL)」的质检单可申请让步接收");
            }
            Integer dup = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_qc_concession "
                    + "WHERE qc_order_id = ? AND deleted = 0 AND approve_status IN ('0','1','2')", Integer.class, qcId);
            if (dup != null && dup > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "该质检单已存在有效让步申请");
            }
            long id = IdWorker.getId();
            String conNo = nextNo("CON", "wms_qc_concession", "concession_no");
            String op = operator();
            jdbcTemplate.update("""
                    INSERT INTO wms_qc_concession
                        (id, concession_no, qc_order_id, qc_no, reason, customer_agree_by, apply_by, apply_at,
                         approve_status, create_by, update_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, NOW(), '0', ?, ?)
                    """, id, conNo, qcId, qcNo, reason, customerAgreeBy, op, op, op);
            flowClient.call("SUBMIT", FLOW_CODE, id, reason, op);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("concessionId", String.valueOf(id));
            out.put("concessionNo", conNo);
            out.put("approveStatus", "1");
            return out;
        });
    }

    public Map<String, Object> concessionApprove(Map<String, Object> body) {
        final Long concessionId = lng(body, "concessionId");
        if (concessionId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "concessionId 必填");
        }
        final boolean approved = boolOf(body.get("approved"));
        final String comment = str(body, "comment");
        List<Map<String, Object>> cons = jdbcTemplate.queryForList("SELECT * FROM wms_qc_concession WHERE id = ? AND deleted = 0", concessionId);
        if (cons.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "让步申请不存在：" + concessionId);
        }
        Map<String, Object> con = cons.get(0);
        String status = String.valueOf(con.get("approve_status"));
        if (!"1".equals(status)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "让步申请当前状态不可审批：" + status);
        }
        Map<String, Object> order = requireOrder(String.valueOf(con.get("qc_no")));
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        String op = operator();
        // 审批动作交内置流程（写 sys_flow_task 并校验角色 warehouse_manager，admin 直通）
        flowClient.call(approved ? "APPROVE" : "REJECT", FLOW_CODE, concessionId, comment, op);
        jdbcTemplate.update("UPDATE wms_qc_concession SET approve_by = ?, approve_at = NOW(), approve_comment = ?, "
                + "update_by = ?, update_time = NOW() WHERE id = ?", op, comment, op, concessionId);

        Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        String judgement = String.valueOf(order.get("judgement"));
        String lockState = String.valueOf(order.get("lock_state"));
        if (approved) {
            Long lockInvId = order.get("lock_inv_id") == null ? null : Long.valueOf(String.valueOf(order.get("lock_inv_id")));
            BigDecimal lockedQty = order.get("locked_qty") == null ? BigDecimal.ZERO : (BigDecimal) order.get("locked_qty");
            boolean unlock = "LOCKED".equals(lockState) && lockInvId != null;
            if (unlock) {
                inventoryCoreService.unlock(lockInvId, lockedQty, HOLD_TYPE, String.valueOf(order.get("qc_no")));
            }
            StringBuilder set = new StringBuilder("judgement = 'CONCESSION', update_by = ?, update_time = NOW() ");
            List<Object> args = new ArrayList<>();
            args.add(op);
            if (unlock) {
                set.append(", lock_state = 'RELEASED' ");
            }
            args.add(qcId);
            int n = jdbcTemplate.update("UPDATE wms_qc_order SET " + set
                    + " WHERE id = ? AND status = 'JUDGED' AND judgement = 'FAIL' AND deleted = 0", args.toArray());
            if (n != 1) {
                if (unlock) {
                    inventoryCoreService.lock(lockInvId, lockedQty, HOLD_TYPE, String.valueOf(order.get("qc_no")));
                }
                throw new BusinessException(BizCode.FIELD_READONLY, "质检单状态已变化，让步接收未生效");
            }
            judgement = "CONCESSION";
            if (unlock) {
                lockState = "RELEASED";
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("concessionId", String.valueOf(concessionId));
        out.put("approveStatus", approved ? "2" : "3");
        out.put("judgement", judgement);
        out.put("lockState", lockState);
        out.put("qcNo", order.get("qc_no"));
        return out;
    }

    // ==================== 分页 / 详情 / 报告 / 追溯 ====================

    public Map<String, Object> page(Map<String, Object> body) {
        int pageNum = intOf(body.getOrDefault("pageNum", 1));
        int pageSize = intOf(body.getOrDefault("pageSize", 20));
        StringBuilder where = new StringBuilder(" WHERE o.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND o.owner_id IN (").append(String.join(",", Collections.nCopies(allowed.size(), "?"))).append(") ");
                args.addAll(allowed);
            }
        } else if (body.get("ownerId") != null && StringUtils.hasText(String.valueOf(body.get("ownerId")))) {
            Long ownerId = Long.valueOf(String.valueOf(body.get("ownerId")));
            ownerScopeGuard.assertQueryAllowed(ownerId);
            where.append(" AND o.owner_id = ? ");
            args.add(ownerId);
        }
        if (StringUtils.hasText(str(body, "qcNo"))) {
            where.append(" AND o.qc_no LIKE ? ");
            args.add("%" + str(body, "qcNo") + "%");
        }
        if (StringUtils.hasText(str(body, "status"))) {
            where.append(" AND o.status = ? ");
            args.add(str(body, "status"));
        }
        if (StringUtils.hasText(str(body, "judgement"))) {
            where.append(" AND o.judgement = ? ");
            args.add(str(body, "judgement"));
        }
        if (StringUtils.hasText(str(body, "sourceType"))) {
            where.append(" AND o.source_type = ? ");
            args.add(str(body, "sourceType"));
        }
        if (StringUtils.hasText(str(body, "batchNo"))) {
            where.append(" AND o.batch_no = ? ");
            args.add(str(body, "batchNo"));
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_qc_order o " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = rows("""
                SELECT o.id, o.qc_no, o.owner_id, ow.owner_name, o.warehouse_id, w.warehouse_name,
                       o.sku_id, s.sku_code, s.sku_name, o.batch_no, o.qty, o.sample_qty, o.source_type, o.source_no,
                       o.supplier_id, sup.supplier_name, o.rule_code, o.status, o.judgement, o.exempt,
                       o.lock_state, o.locked_qty, o.outbound_block, o.inspector, o.judged_by, o.judged_at,
                       o.inspection_note, o.create_time,
                       (SELECT COUNT(*) FROM wms_qc_concession c WHERE c.qc_order_id = o.id AND c.deleted = 0
                          AND c.approve_status IN ('0','1')) AS pending_concession
                FROM wms_qc_order o
                LEFT JOIN wms_owner ow ON ow.id = o.owner_id
                LEFT JOIN wms_warehouse w ON w.id = o.warehouse_id
                LEFT JOIN wms_sku s ON s.id = o.sku_id
                LEFT JOIN wms_supplier sup ON sup.id = o.supplier_id
                """ + where + " ORDER BY o.id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", rows);
        return out;
    }

    public Map<String, Object> detail(Long id) {
        Map<String, Object> order = one("SELECT * FROM wms_qc_order WHERE id = ? AND deleted = 0", id);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "质检单不存在：" + id);
        }
        ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : order.entrySet()) {
            String key = camel(e.getKey());
            Object val = e.getValue();
            if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                val = String.valueOf(val);
            }
            out.put(key, val);
        }
        out.put("items", rows("SELECT id, item_code, item_name, standard, sample_qty, defect_qty, result, remark "
                + "FROM wms_qc_item WHERE qc_order_id = ? AND deleted = 0 ORDER BY id", id));
        out.put("concession", latestConcession(id));
        out.put("exemptLog", rows("SELECT id, rule_id, rule_type, ref_id, reason, operator, create_time "
                + "FROM wms_qc_exempt_log WHERE qc_order_id = ? ORDER BY id DESC LIMIT 1", id));
        return out;
    }

    public Map<String, Object> report(String qcNo) {
        Map<String, Object> order = requireOrder(qcNo);
        Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(order.get("owner_id"))));
        List<Map<String, Object>> headers = rows("""
                SELECT o.qc_no, o.owner_id, ow.owner_name, o.warehouse_id, w.warehouse_name, o.sku_id,
                       s.sku_code, s.sku_name, o.batch_no, o.qty, o.sample_qty, o.source_type, o.source_no,
                       sup.supplier_name, o.rule_code, o.status, o.judgement, o.exempt, o.inspector,
                       o.judged_by, o.judged_at, o.inspection_note, o.lock_state, o.locked_qty,
                       o.outbound_block, o.create_time
                FROM wms_qc_order o
                LEFT JOIN wms_owner ow ON ow.id = o.owner_id
                LEFT JOIN wms_warehouse w ON w.id = o.warehouse_id
                LEFT JOIN wms_sku s ON s.id = o.sku_id
                LEFT JOIN wms_supplier sup ON sup.id = o.supplier_id
                WHERE o.id = ?""", qcId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("header", headers.isEmpty() ? Map.of() : headers.get(0));
        out.put("items", rows("SELECT item_code, item_name, standard, sample_qty, defect_qty, result, remark "
                + "FROM wms_qc_item WHERE qc_order_id = ? AND deleted = 0 ORDER BY id", qcId));
        out.put("concession", latestConcession(qcId));
        out.put("trace", traceChain(order));
        out.put("generatedAt", now());
        return out;
    }

    public Map<String, Object> trace(String qcNo, String batchNo) {
        if (!StringUtils.hasText(qcNo) && !StringUtils.hasText(batchNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "qcNo/batchNo 至少传一个");
        }
        StringBuilder where = new StringBuilder(" WHERE o.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND o.owner_id IN (").append(String.join(",", Collections.nCopies(allowed.size(), "?"))).append(") ");
                args.addAll(allowed);
            }
        }
        if (StringUtils.hasText(qcNo)) {
            where.append(" AND o.qc_no = ? ");
            args.add(qcNo.trim());
        }
        if (StringUtils.hasText(batchNo)) {
            where.append(" AND o.batch_no = ? ");
            args.add(batchNo.trim());
        }
        List<Map<String, Object>> orders = rows("SELECT o.id, o.qc_no, o.owner_id, o.batch_no, o.sku_id, o.qty, "
                + "o.sample_qty, o.source_type, o.source_no, o.status, o.judgement, o.lock_state, o.locked_qty, "
                + "o.outbound_block, o.create_time FROM wms_qc_order o " + where + " ORDER BY o.id DESC LIMIT 50", args.toArray());
        String batch = StringUtils.hasText(batchNo) ? batchNo.trim()
                : (orders.isEmpty() ? null : String.valueOf(orders.get(0).get("batchNo")));
        if (allowed != null && orders.isEmpty()) {
            // 货主视角下查不到任何本货主的质检单时，连带不返回该批次的库存流水，避免跨货主探知
            batch = null;
        }
        List<Map<String, Object>> txns = StringUtils.hasText(batch)
                ? rows("SELECT id, txn_type, ref_order_no, batch_no, qty_change, qty_before, qty_after, remark, create_time "
                + "FROM wms_inventory.wms_inventory_txn WHERE deleted = 0 AND batch_no = ? ORDER BY id DESC LIMIT 100", batch)
                : List.of();
        List<Map<String, Object>> holds = new ArrayList<>();
        for (Map<String, Object> o : orders) {
            Map<String, Object> h = new LinkedHashMap<>();
            h.put("qcNo", o.get("qcNo"));
            h.put("lockState", o.get("lockState"));
            h.put("lockedQty", o.get("lockedQty"));
            holds.add(h);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batchNo", batch);
        out.put("orders", orders);
        out.put("txns", txns);
        out.put("holds", holds);
        return out;
    }

    // ==================== F-10 抽样规则 ====================

    public Map<String, Object> rulePage(Map<String, Object> body) {
        return simplePage("wms_qc_sampling_rule", "rule_code, rule_name, apply_category_id, aql_level, sample_ratio, "
                + "sample_table, enabled, remark, create_time", "rule_code", body);
    }

    public Map<String, Object> ruleSave(Map<String, Object> body) {
        Long id = lng(body, "id");
        String code = req(body, "ruleCode", "规则编码");
        String name = req(body, "ruleName", "规则名称");
        BigDecimal ratio = dec(body, "sampleRatio");
        if (ratio == null) {
            ratio = new BigDecimal("0.1");
        }
        if (ratio.signum() <= 0 || ratio.compareTo(BigDecimal.ONE) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "抽样比例 sampleRatio 必须大于 0 且不超过 1");
        }
        String table = str(body, "sampleTable");
        if (table != null && !table.startsWith("{")) {
            throw new BusinessException(BizCode.BIZ_FAIL, "sampleTable 必须是 JSON 对象文本，如 {\"50\":5}");
        }
        assertUnique("wms_qc_sampling_rule", "rule_code", code, id, "规则编码已存在：" + code);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("rule_code", code);
        v.put("rule_name", name);
        v.put("apply_category_id", body.get("applyCategoryId") == null ? 0L : lng(body, "applyCategoryId"));
        v.put("aql_level", str(body, "aqlLevel"));
        v.put("sample_ratio", ratio);
        v.put("sample_table", table);
        v.put("enabled", flagOf(body.get("enabled"), 1));
        v.put("remark", str(body, "remark"));
        return persist("wms_qc_sampling_rule", id, v, Map.of("ruleCode", code));
    }

    public Map<String, Object> ruleDelete(Map<String, Object> body) {
        return simpleDelete("wms_qc_sampling_rule", body, null);
    }

    // ==================== F-11 检验项目 ====================

    public Map<String, Object> itemPage(Map<String, Object> body) {
        return simplePage("wms_qc_inspect_item", "item_code, item_name, apply_category_id, inspect_method, standard, "
                + "required, enabled, remark, create_time", "item_code", body);
    }

    public Map<String, Object> itemSave(Map<String, Object> body) {
        Long id = lng(body, "id");
        String code = req(body, "itemCode", "项目编码");
        String name = req(body, "itemName", "项目名称");
        assertUnique("wms_qc_inspect_item", "item_code", code, id, "项目编码已存在：" + code);
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("item_code", code);
        v.put("item_name", name);
        v.put("apply_category_id", body.get("applyCategoryId") == null ? 0L : lng(body, "applyCategoryId"));
        v.put("inspect_method", str(body, "inspectMethod"));
        v.put("standard", str(body, "standard"));
        v.put("required", flagOf(body.get("required"), 1));
        v.put("enabled", flagOf(body.get("enabled"), 1));
        v.put("remark", str(body, "remark"));
        return persist("wms_qc_inspect_item", id, v, Map.of("itemCode", code));
    }

    public Map<String, Object> itemDelete(Map<String, Object> body) {
        Map<String, Object> out = simpleDelete("wms_qc_inspect_item", body, null);
        return out;
    }

    // ==================== F-14 免检规则 ====================

    public Map<String, Object> exemptionPage(Map<String, Object> body) {
        return simplePage("wms_qc_exemption", "exemption_type, ref_id, ref_name, reason, enabled, remark, create_time",
                "reason", body);
    }

    public Map<String, Object> exemptionSave(Map<String, Object> body) {
        Long id = lng(body, "id");
        String type = req(body, "exemptionType", "免检类型");
        if (!"SKU".equals(type) && !"SUPPLIER".equals(type)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "exemptionType 仅支持 SKU/SUPPLIER");
        }
        Long refId = lng(body, "refId");
        if (refId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "refId 必填");
        }
        String refName;
        if ("SKU".equals(type)) {
            Map<String, Object> sku = one("SELECT id, sku_code, sku_name FROM wms_sku WHERE id = ? AND deleted = 0", refId);
            if (sku == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "SKU 不存在：" + refId);
            }
            refName = sku.get("sku_code") + " " + sku.get("sku_name");
        } else {
            Map<String, Object> sup = one("SELECT id, supplier_name FROM wms_supplier WHERE id = ? AND deleted = 0", refId);
            if (sup == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "供应商不存在：" + refId);
            }
            refName = String.valueOf(sup.get("supplier_name"));
        }
        String reason = req(body, "reason", "免检依据");
        Integer dup = id == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_qc_exemption WHERE deleted = 0 AND exemption_type = ? AND ref_id = ?", Integer.class, type, refId)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_qc_exemption WHERE deleted = 0 AND exemption_type = ? AND ref_id = ? AND id <> ?", Integer.class, type, refId, id);
        if (dup != null && dup > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "该对象已配置免检规则");
        }
        Map<String, Object> v = new LinkedHashMap<>();
        v.put("exemption_type", type);
        v.put("ref_id", refId);
        v.put("ref_name", refName);
        v.put("reason", reason);
        v.put("enabled", flagOf(body.get("enabled"), 1));
        v.put("remark", str(body, "remark"));
        return persist("wms_qc_exemption", id, v, Map.of("refName", refName));
    }

    public Map<String, Object> exemptionDelete(Map<String, Object> body) {
        return simpleDelete("wms_qc_exemption", body, null);
    }

    // ==================== 内部工具 ====================

    private List<Map<String, Object>> traceChain(Map<String, Object> order) {
        Long qcId = Long.valueOf(String.valueOf(order.get("id")));
        String batch = String.valueOf(order.get("batch_no") == null ? "" : order.get("batch_no"));
        List<Map<String, Object>> chain = new ArrayList<>();
        Map<String, Object> step1 = new LinkedHashMap<>();
        step1.put("step", "质检单");
        step1.put("value", order.get("qc_no"));
        step1.put("detail", order.get("source_type") + " / " + (order.get("source_no") == null ? "—" : order.get("source_no")));
        chain.add(step1);
        Map<String, Object> step2 = new LinkedHashMap<>();
        step2.put("step", "批次");
        step2.put("value", batch.isEmpty() ? "—" : batch);
        step2.put("detail", "SKU " + order.get("sku_id"));
        chain.add(step2);
        if (StringUtils.hasText(batch)) {
            List<Map<String, Object>> txns = rows("SELECT id, txn_type, ref_order_no, qty_change, qty_after, create_time "
                    + "FROM wms_inventory.wms_inventory_txn WHERE deleted = 0 AND batch_no = ? ORDER BY id DESC LIMIT 20", batch);
            for (Map<String, Object> t : txns) {
                Map<String, Object> s = new LinkedHashMap<>();
                s.put("step", "库存流水");
                s.put("value", t.get("txnType"));
                s.put("detail", "数量 " + t.get("qtyChange") + " → 结存 " + t.get("qtyAfter")
                        + " 单号 " + (t.get("refOrderNo") == null ? "—" : t.get("refOrderNo")) + " @ " + t.get("createTime"));
                chain.add(s);
            }
        }
        Map<String, Object> last = latestConcession(qcId);
        if (last != null) {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("step", "让步申请");
            c.put("value", last.get("concessionNo"));
            c.put("detail", "状态 " + last.get("approveStatus") + " / " + last.get("reason"));
            chain.add(c);
        }
        return chain;
    }

    private Map<String, Object> latestConcession(Long qcId) {
        List<Map<String, Object>> rows = rows("SELECT id, concession_no, reason, customer_agree_by, apply_by, apply_at, "
                + "approve_status, approve_by, approve_at, approve_comment, create_time "
                + "FROM wms_qc_concession WHERE qc_order_id = ? AND deleted = 0 ORDER BY id DESC LIMIT 1", qcId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private Map<String, Object> requireOrder(String qcNo) {
        Map<String, Object> order = one("SELECT * FROM wms_qc_order WHERE qc_no = ? AND deleted = 0", qcNo);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "质检单不存在：" + qcNo);
        }
        return order;
    }

    /** 校验单个检验项并组装待落库字段（纯校验，不写库；校验通过后才允许推进订单状态） */
    private Map<String, Object> prepareItem(Map<String, Object> it, BigDecimal sampleQty) {
        String code = str(it, "itemCode");
        Map<String, Object> def = one("SELECT item_code, item_name, standard FROM wms_qc_inspect_item "
                + "WHERE item_code = ? AND deleted = 0", code);
        if (def == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "检验项不存在：" + code);
        }
        BigDecimal defect = dec(it, "defectQty") == null ? BigDecimal.ZERO : dec(it, "defectQty");
        if (defect.signum() < 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "不合格数 defectQty 不能为负：" + code);
        }
        String result = str(it, "result");
        if (!StringUtils.hasText(result)) {
            result = defect.signum() > 0 ? "UNQUALIFIED" : "QUALIFIED";
        }
        if (!"QUALIFIED".equals(result) && !"UNQUALIFIED".equals(result)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "result 仅支持 QUALIFIED/UNQUALIFIED");
        }
        if (defect.signum() > 0 && "QUALIFIED".equals(result)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "检验项 " + code + " 存在不合格数，结论不能为 QUALIFIED");
        }
        if (defect.signum() == 0 && "UNQUALIFIED".equals(result)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "检验项 " + code + " 不合格数为 0，结论不能为 UNQUALIFIED");
        }
        BigDecimal itemSample = dec(it, "sampleQty") == null ? sampleQty : dec(it, "sampleQty");
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("itemCode", code);
        p.put("itemName", def.get("item_name"));
        p.put("standard", def.get("standard"));
        p.put("sampleQty", itemSample == null ? BigDecimal.ZERO : itemSample);
        p.put("defectQty", defect);
        p.put("result", result);
        p.put("remark", str(it, "remark"));
        return p;
    }

    private BigDecimal calcSampleQty(Map<String, Object> rule, BigDecimal qty) {
        if (rule == null) {
            BigDecimal fallback = qty.multiply(new BigDecimal("0.1")).setScale(0, RoundingMode.CEILING);
            return clampSample(fallback, qty);
        }
        String table = rule.get("sample_table") == null ? null : String.valueOf(rule.get("sample_table"));
        if (StringUtils.hasText(table)) {
            BigDecimal bestQty = null;
            BigDecimal bestKey = null;
            String inner = table.trim().replaceAll("^\\{|\\}$", "");
            for (String pair : inner.split(",")) {
                String[] kv = pair.split(":");
                if (kv.length != 2) continue;
                try {
                    BigDecimal key = new BigDecimal(kv[0].replace("\"", "").trim());
                    BigDecimal val = new BigDecimal(kv[1].replace("\"", "").trim());
                    if (key.compareTo(qty) <= 0 && (bestKey == null || key.compareTo(bestKey) > 0)) {
                        bestKey = key;
                        bestQty = val;
                    }
                } catch (NumberFormatException ignored) {
                    // 非法片段忽略，走比例兜底
                }
            }
            if (bestQty != null) {
                return clampSample(bestQty, qty);
            }
        }
        BigDecimal ratio = rule.get("sample_ratio") == null ? new BigDecimal("0.1") : (BigDecimal) rule.get("sample_ratio");
        BigDecimal val = qty.multiply(ratio).setScale(0, RoundingMode.CEILING);
        return clampSample(val, qty);
    }

    private BigDecimal clampSample(BigDecimal val, BigDecimal qty) {
        if (val.compareTo(BigDecimal.ONE) < 0) return BigDecimal.ONE.min(qty);
        return val.compareTo(qty) > 0 ? qty : val;
    }

    private String nextNo(String prefix, String table, String col) {
        String date = LocalDate.now().format(DateTimeFormatter.BASIC_ISO_DATE);
        for (int i = 0; i < 5; i++) {
            long seq = Math.floorMod(IdWorker.getId(), 1_000_000L);
            String no = prefix + date + String.format("%06d", seq);
            Integer c = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + col + " = ?", Integer.class, no);
            if (c == null || c == 0) {
                return no;
            }
        }
        return prefix + date + String.format("%06d", Math.floorMod(System.nanoTime(), 1_000_000L));
    }

    private Map<String, Object> simplePage(String table, String cols, String keywordCol, Map<String, Object> body) {
        int pageNum = intOf(body.getOrDefault("pageNum", 1));
        int pageSize = intOf(body.getOrDefault("pageSize", 20));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        String kw = str(body, "keyword");
        if (StringUtils.hasText(kw)) {
            where.append(" AND (").append(keywordCol).append(" LIKE ? OR ").append(keywordCol).append(" = ?) ");
            args.add("%" + kw + "%");
            args.add(kw);
        }
        String type = str(body, "exemptionType");
        if (StringUtils.hasText(type)) {
            where.append(" AND exemption_type = ? ");
            args.add(type);
        }
        if (body.get("enabled") != null && StringUtils.hasText(String.valueOf(body.get("enabled")))) {
            where.append(" AND enabled = ? ");
            args.add(intOf(body.get("enabled")));
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> records = rows("SELECT id, " + cols + " FROM " + table + where
                + " ORDER BY id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    private Map<String, Object> simpleDelete(String table, Map<String, Object> body, String codeCol) {
        Long id = lng(body, "id");
        if (id == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        }
        int n = jdbcTemplate.update("UPDATE " + table + " SET deleted = 1, update_by = ?, update_time = NOW() "
                + "WHERE id = ? AND deleted = 0", operator(), id);
        if (n == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "记录不存在：" + id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        return out;
    }

    private Map<String, Object> persist(String table, Long id, Map<String, Object> values, Map<String, String> echo) {
        String op = operator();
        Long outId = id;
        if (id == null) {
            outId = IdWorker.getId();
            StringBuilder cols = new StringBuilder("id, ");
            StringBuilder marks = new StringBuilder("?, ");
            List<Object> args = new ArrayList<>();
            args.add(outId);
            for (Map.Entry<String, Object> e : values.entrySet()) {
                cols.append(e.getKey()).append(", ");
                marks.append("?, ");
                args.add(e.getValue());
            }
            cols.append("create_by, update_by");
            marks.append("?, ?");
            args.add(op);
            args.add(op);
            jdbcTemplate.update("INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ")", args.toArray());
        } else {
            StringBuilder set = new StringBuilder();
            List<Object> args = new ArrayList<>();
            for (Map.Entry<String, Object> e : values.entrySet()) {
                if (set.length() > 0) set.append(", ");
                set.append(e.getKey()).append(" = ?");
                args.add(e.getValue());
            }
            args.add(op);
            args.add(id);
            int n = jdbcTemplate.update("UPDATE " + table + " SET " + set + ", update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0", args.toArray());
            if (n == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "记录不存在：" + id);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(outId));
        out.putAll(echo);
        return out;
    }

    private void assertUnique(String table, String col, String value, Long excludeId, String msg) {
        Integer c = excludeId == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + col + " = ? AND deleted = 0", Integer.class, value)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + col + " = ? AND deleted = 0 AND id <> ?", Integer.class, value, excludeId);
        if (c != null && c > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg);
        }
    }

    private <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay;
        try {
            replay = StringUtils.hasText(requestId) ? idempotentService.beginOrReplay(requestId.trim(), action, "") : null;
        } catch (BusinessException e) {
            throw e;
        } catch (RuntimeException e) {
            // 环境/数据库级异常原样抛（同行/连接问题），不吞
            throw e;
        }
        if (replay != null) {
            @SuppressWarnings("unchecked")
            T r = (T) replay;
            return r;
        }
        try {
            Map<String, Object> result = body.get();
            if (StringUtils.hasText(requestId)) {
                idempotentService.finish(requestId.trim(), result);
            }
            @SuppressWarnings("unchecked")
            T r = (T) result;
            return r;
        } catch (RuntimeException e) {
            // 本服务无 @Transactional（库存独立事务），失败时手工释放幂等占位，保证用户重试可再次执行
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

    private Map<String, Object> result(Long id, String qcNo, String status, String judgement, int exempt,
                                       BigDecimal sampleQty, Object ruleCode, String lockState,
                                       BigDecimal lockedQty, Long lockInvId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("qcNo", qcNo);
        out.put("status", status);
        out.put("judgement", judgement);
        out.put("exempt", exempt);
        out.put("sampleQty", plain(sampleQty));
        out.put("ruleCode", ruleCode);
        out.put("lockState", lockState);
        out.put("lockedQty", plain(lockedQty));
        out.put("lockInvId", lockInvId == null ? null : String.valueOf(lockInvId));
        return out;
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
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
                if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                    val = String.valueOf(val);
                }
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

    private static String now() {
        return java.time.LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String req(Map<String, Object> b, String key, String label) {
        String s = str(b, key);
        if (!StringUtils.hasText(s)) {
            throw new BusinessException(BizCode.BIZ_FAIL, label + "(" + key + ") 必填");
        }
        return s;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static BigDecimal dec(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return new BigDecimal(String.valueOf(v).trim());
    }

    private static int intOf(Object v) {
        if (v == null) return 0;
        if (v instanceof Number n) return n.intValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? 0 : Integer.parseInt(s);
    }

    private static boolean boolOf(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }

    private static Integer flagOf(Object v, int dft) {
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return dft;
        return boolOf(v) ? 1 : 0;
    }

    private static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
    }
}
