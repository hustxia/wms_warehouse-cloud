package com.wms_warehouse.service;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * V8.0 维度收口：多组织（M2-12）/ 包装单位换算（M1-11）/ 序列号规则（M1-13）。
 *
 * <p><b>数据边界</b>：只写主库 wms_warehouse 的 {@code wms_org} / {@code sys_user_org} /
 * {@code wms_sku_pack_conv} / {@code wms_sn_rule} 四张表，以及既有的 SN 唯一台账
 * {@code wms_sn_registry}（V4.0 建表，本版不另建台账）。<b>不持有也不修改任何库存数量</b>，
 * 包装换算只做「乘法折算」，不引入第二套库存数量口径。
 *
 * <p><b>组织语义</b>：单层组织（不建组织树，{@code parent_id} 恒写 0）；单据 {@code org_id}
 * 可空，为空即视为「默认组织」（{@code wms_org.is_default = 1}）。查询按 org 过滤时
 * <b>fail-closed</b>：越权组织返回空集（HTTP 200 + 空 records），不抛 500。
 *
 * <p><b>幂等</b>：所有写端点以请求自带 {@code requestId} 为幂等键（{@code wms_request_log}），
 * 重放直接回放上次结果并带 {@code replayed:true}，不重复落库。
 *
 * <p><b>只读字段</b>：换算系数 {@code convRate} 与 SN 生成结果由服务端计算/生成，
 * 前端回传的 {@code snCodes} 一律忽略（生成端点不接受外部 SN 码）。
 */
@Service
public class V80MasterService {

    /** 组织类型中文穷举（前端枚举唯一真源在 views/v80_master/api.js，此处为服务端契约镜像） */
    private static final Map<String, String> ORG_TYPES = new LinkedHashMap<>();
    private static final Map<String, String> DATE_PARTS = new LinkedHashMap<>();
    private static final Map<String, String> DOC_TYPES = new LinkedHashMap<>();

    static {
        ORG_TYPES.put("HEADQUARTER", "总部");
        ORG_TYPES.put("OPERATION", "运营中心");
        DATE_PARTS.put("NONE", "不含日期");
        DATE_PARTS.put("YYMMDD", "年月日(6 位)");
        DATE_PARTS.put("YYYYMMDD", "年月日(8 位)");
        DATE_PARTS.put("YYMM", "年月(4 位)");
        DOC_TYPES.put("INBOUND", "入库单");
        DOC_TYPES.put("OUTBOUND", "出库单");
        DOC_TYPES.put("ALL", "入库单 + 出库单");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== 元数据 ====================

    public Map<String, Object> meta() {
        OrgScope scope = currentOrgScope();
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("orgTypes", ORG_TYPES);
        enums.put("dateParts", DATE_PARTS);
        enums.put("docTypes", DOC_TYPES);
        out.put("enums", enums);
        List<Map<String, Object>> orgs = stringifyIds(rows(
                "SELECT id, org_code, org_name, org_type, is_default, status, remark FROM wms_org WHERE deleted = 0 ORDER BY id"));
        if (scope.allowed() != null) {
            orgs.removeIf(o -> !scope.allowed().contains(toLong(o.get("id"))));
        }
        out.put("orgs", orgs);
        out.put("defaultOrgId", scope.defaultOrgId() == null ? null : String.valueOf(scope.defaultOrgId()));
        out.put("orgScope", scope.toView());
        out.put("packUnits", stringifyIds(rows(
                "SELECT id, unit_code, unit_name, base_unit, conv_rate, status FROM wms_pack_unit WHERE deleted = 0 ORDER BY id")));
        out.put("skus", stringifyIds(rows(
                "SELECT id, sku_code, sku_name, unit, is_serial FROM wms_sku WHERE deleted = 0 ORDER BY id")));
        out.put("currentUser", operator());
        return out;
    }

    /** 当前登录用户的组织范围（前端只读展示；服务间取范围走 /internal/org/scope）。 */
    public Map<String, Object> orgScope() {
        return currentOrgScope().toView();
    }

    // ==================== 组织主数据 CRUD（单层） ====================

    public Map<String, Object> orgPage(Map<String, Object> body) {
        OrgScope scope = currentOrgScope();
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendLike(where, args, "org_code", str(body, "orgCode"));
        appendLike(where, args, "org_name", str(body, "orgName"));
        appendEq(where, args, "status", str(body, "status"));
        if (scope.allowed() != null) {
            if (scope.allowed().isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND id IN (").append(marks(scope.allowed().size())).append(") ");
                args.addAll(scope.allowed());
            }
        }
        return page("SELECT COUNT(*) FROM wms_org" + where,
                "SELECT * FROM wms_org" + where + " ORDER BY is_default DESC, id", args, body);
    }

    public Map<String, Object> orgSave(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_ORG_SAVE", () -> {
            OrgScope scope = currentOrgScope();
            Long id = lng(body, "id");
            String code = requireText(body, "orgCode", "组织编码");
            String name = requireText(body, "orgName", "组织名称");
            String orgType = str(body, "orgType") == null ? "OPERATION" : str(body, "orgType").toUpperCase();
            if (!ORG_TYPES.containsKey(orgType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "未知组织类型：" + orgType);
            }
            Integer status = intOr(body.get("status"), 1);
            assertUnique("wms_org", "org_code", code, id, "组织编码已存在：" + code);
            if (id != null && scope.allowed() != null && !scope.allowed().contains(id)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "无权维护组织：" + id);
            }
            String op = operator();
            String remark = str(body, "remark");
            if (id == null) {
                id = nextId("wms_org");
                jdbcTemplate.update("INSERT INTO wms_org (id, org_code, org_name, parent_id, org_type, is_default, "
                                + "status, remark, create_by, update_by) VALUES (?, ?, ?, 0, ?, 0, ?, ?, ?, ?)",
                        id, code, name, orgType, status, remark, op, op);
            } else {
                jdbcTemplate.update("UPDATE wms_org SET org_code = ?, org_name = ?, parent_id = 0, org_type = ?, "
                                + "status = ?, remark = ?, update_by = ? WHERE id = ? AND deleted = 0",
                        code, name, orgType, status, remark, op, id);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("orgCode", code);
            out.put("replayed", false);
            return out;
        });
    }

    public Map<String, Object> orgRemove(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_ORG_DELETE", () -> {
            OrgScope scope = currentOrgScope();
            Long id = requireLong(body, "id", "组织ID");
            if (scope.allowed() != null && !scope.allowed().contains(id)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "无权维护组织：" + id);
            }
            Map<String, Object> org = findOne("SELECT id, org_code, is_default FROM wms_org WHERE id = ? AND deleted = 0", id);
            if (org == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "组织不存在：" + id);
            }
            if (intOr(org.get("is_default"), 0) == 1) {
                throw new BusinessException(BizCode.BIZ_FAIL, "默认组织不允许删除，请先把默认标记移到其它组织");
            }
            int docs = count("SELECT COUNT(*) FROM wms_inbound_order WHERE org_id = ? AND deleted = 0", id)
                    + count("SELECT COUNT(*) FROM wms_outbound_order WHERE org_id = ? AND deleted = 0", id);
            if (docs > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "该组织已被 " + docs + " 张单据引用，不允许删除");
            }
            jdbcTemplate.update("UPDATE wms_org SET deleted = 1, update_by = ? WHERE id = ?", operator(), id);
            jdbcTemplate.update("UPDATE sys_user_org SET deleted = 1, update_by = ? WHERE org_id = ?", operator(), id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("deleted", true);
            out.put("replayed", false);
            return out;
        });
    }

    /** 切换默认组织（默认组织只有一行；单据 org_id 为空的都归它）。 */
    public Map<String, Object> orgSetDefault(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_ORG_DEFAULT", () -> {
            OrgScope scope = currentOrgScope();
            Long id = requireLong(body, "id", "组织ID");
            if (scope.allowed() != null && !scope.allowed().contains(id)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "无权维护组织：" + id);
            }
            if (count("SELECT COUNT(*) FROM wms_org WHERE id = ? AND deleted = 0", id) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "组织不存在：" + id);
            }
            String op = operator();
            jdbcTemplate.update("UPDATE wms_org SET is_default = 0, update_by = ? WHERE is_default = 1 AND id <> ?", op, id);
            jdbcTemplate.update("UPDATE wms_org SET is_default = 1, update_by = ? WHERE id = ?", op, id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("isDefault", 1);
            out.put("replayed", false);
            return out;
        });
    }

    // ==================== 单据 org 维度：查询过滤 + 落库/继承 ====================

    /**
     * 单据按组织过滤查询（fail-closed）。
     *
     * <p>越权组织的过滤结果是空集而不是异常：A 组织用户查 B 组织单据应看到「没有数据」，
     * 而不是 500——500 会让前端把权限问题当成系统故障去报障。
     */
    public Map<String, Object> docPage(Map<String, Object> body) {
        OrgScope scope = currentOrgScope();
        String docType = str(body, "docType") == null ? "INBOUND" : str(body, "docType").toUpperCase();
        if (!DOC_TYPES.containsKey(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "未知单据类型：" + docType);
        }
        StringBuilder union = new StringBuilder();
        if (!"OUTBOUND".equals(docType)) {
            union.append("SELECT 'INBOUND' AS doc_type, id, order_no, org_id, owner_id, warehouse_id, status, create_time "
                    + "FROM wms_inbound_order WHERE deleted = 0 ");
        }
        if ("ALL".equals(docType)) {
            union.append(" UNION ALL ");
        }
        if (!"INBOUND".equals(docType)) {
            union.append("SELECT 'OUTBOUND' AS doc_type, id, order_no, org_id, owner_id, warehouse_id, status, create_time "
                    + "FROM wms_outbound_order WHERE deleted = 0 ");
        }
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendLike(where, args, "order_no", str(body, "orderNo"));
        appendEq(where, args, "status", str(body, "status"));
        if (lng(body, "ownerId") != null) {
            where.append(" AND owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendOrgCondition(where, args, scope, lng(body, "orgId"));
        String from = " FROM (" + union + ") t ";
        Map<String, Object> out = page("SELECT COUNT(*)" + from + where,
                "SELECT *" + from + where + " ORDER BY create_time DESC, id DESC", args, body);
        Map<String, String> orgNames = new LinkedHashMap<>();
        for (Map<String, Object> org : rows("SELECT id, org_name FROM wms_org WHERE deleted = 0")) {
            orgNames.put(String.valueOf(org.get("id")), String.valueOf(org.get("org_name")));
        }
        for (Map<String, Object> r : asRecords(out)) {
            Object orgId = r.get("orgId");
            r.put("orgName", orgId == null
                    ? (scope.defaultOrgId() == null ? "默认组织(未配置)" : "默认组织")
                    : orgNames.getOrDefault(String.valueOf(orgId), String.valueOf(orgId)));
            r.put("docTypeLabel", DOC_TYPES.getOrDefault(String.valueOf(r.get("docType")), String.valueOf(r.get("docType"))));
        }
        out.put("orgScope", scope.toView());
        return out;
    }

    /**
     * 单据组织归属落库/继承：把 org_id 写到指定单据上。
     *
     * <p>主流程接入（建单时自动继承当前用户组织）本版未做，接入点见设计文档「待接入钩子」。
     */
    public Map<String, Object> docBindOrg(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_DOC_BIND_ORG", () -> {
            OrgScope scope = currentOrgScope();
            String docType = str(body, "docType") == null ? "INBOUND" : str(body, "docType").toUpperCase();
            if (!"INBOUND".equals(docType) && !"OUTBOUND".equals(docType)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "docType 只支持 INBOUND / OUTBOUND");
            }
            Long docId = requireLong(body, "docId", "单据ID");
            Long orgId = requireLong(body, "orgId", "组织ID");
            if (scope.allowed() != null && !scope.allowed().contains(orgId)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "无权把单据归入组织：" + orgId);
            }
            if (count("SELECT COUNT(*) FROM wms_org WHERE id = ? AND deleted = 0 AND status = 1", orgId) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "组织不存在或已停用：" + orgId);
            }
            String table = "INBOUND".equals(docType) ? "wms_inbound_order" : "wms_outbound_order";
            Map<String, Object> doc = findOne("SELECT id, order_no, org_id FROM " + table + " WHERE id = ? AND deleted = 0", docId);
            if (doc == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "单据不存在：" + docId);
            }
            jdbcTemplate.update("UPDATE " + table + " SET org_id = ?, update_by = ? WHERE id = ?",
                    orgId, UserContext.getUserId(), docId);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("docType", docType);
            out.put("docId", String.valueOf(docId));
            out.put("docNo", doc.get("order_no"));
            out.put("orgId", String.valueOf(orgId));
            out.put("replayed", false);
            return out;
        });
    }

    // ==================== 包装单位换算（SKU × 单位 → 基本单位系数） ====================

    public Map<String, Object> packConvPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE c.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (lng(body, "skuId") != null) {
            where.append(" AND c.sku_id = ? ");
            args.add(lng(body, "skuId"));
        }
        if (lng(body, "unitId") != null) {
            where.append(" AND c.unit_id = ? ");
            args.add(lng(body, "unitId"));
        }
        appendEq(where, args, "c.status", str(body, "status"));
        appendLike(where, args, "c.unit_name", str(body, "keyword"));
        Map<String, Object> out = page(
                "SELECT COUNT(*) FROM wms_sku_pack_conv c" + where,
                "SELECT c.*, s.sku_code, s.sku_name FROM wms_sku_pack_conv c "
                        + "LEFT JOIN wms_sku s ON s.id = c.sku_id" + where + " ORDER BY c.sku_id, c.unit_id",
                args, body);
        return out;
    }

    public Map<String, Object> packConvSave(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_PACK_SAVE", () -> {
            Long id = lng(body, "id");
            Long skuId = lng(body, "skuId") == null ? 0L : lng(body, "skuId");
            Long unitId = requireLong(body, "unitId", "包装单位ID");
            BigDecimal rate = body.get("convRate") == null ? null : dec(body, "convRate");
            if (rate == null || rate.signum() <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "换算系数必须大于 0");
            }
            if (rate.scale() > 6) {
                rate = rate.setScale(6, RoundingMode.HALF_UP);
            }
            Map<String, Object> unit = findOne(
                    "SELECT id, unit_code, unit_name, base_unit, conv_rate FROM wms_pack_unit WHERE id = ? AND deleted = 0", unitId);
            if (unit == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "包装单位不存在：" + unitId);
            }
            if (skuId != 0L && count("SELECT COUNT(*) FROM wms_sku WHERE id = ? AND deleted = 0", skuId) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
            }
            Map<String, Object> dup = findOne(
                    "SELECT id FROM wms_sku_pack_conv WHERE sku_id = ? AND unit_id = ? AND deleted = 0", skuId, unitId);
            if (dup != null && (id == null || !String.valueOf(dup.get("id")).equals(String.valueOf(id)))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "该 SKU 与包装单位的换算行已存在，请直接编辑");
            }
            Integer status = intOr(body.get("status"), 1);
            String op = operator();
            String remark = str(body, "remark");
            if (id == null) {
                id = nextId("wms_sku_pack_conv");
                jdbcTemplate.update("INSERT INTO wms_sku_pack_conv (id, sku_id, unit_id, unit_code, unit_name, base_unit, "
                                + "conv_rate, status, remark, create_by, update_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        id, skuId, unitId, unit.get("unit_code"), unit.get("unit_name"),
                        unit.get("base_unit") == null ? "件" : unit.get("base_unit"), rate, status, remark, op, op);
            } else {
                jdbcTemplate.update("UPDATE wms_sku_pack_conv SET unit_id = ?, unit_code = ?, unit_name = ?, base_unit = ?, "
                                + "conv_rate = ?, status = ?, remark = ?, update_by = ? WHERE id = ? AND deleted = 0",
                        unitId, unit.get("unit_code"), unit.get("unit_name"),
                        unit.get("base_unit") == null ? "件" : unit.get("base_unit"), rate, status, remark, op, id);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("skuId", String.valueOf(skuId));
            out.put("unitId", String.valueOf(unitId));
            out.put("convRate", rate);
            out.put("replayed", false);
            return out;
        });
    }

    public Map<String, Object> packConvRemove(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_PACK_DELETE", () -> {
            Long id = requireLong(body, "id", "换算行ID");
            if (count("SELECT COUNT(*) FROM wms_sku_pack_conv WHERE id = ? AND deleted = 0", id) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "换算行不存在：" + id);
            }
            jdbcTemplate.update("UPDATE wms_sku_pack_conv SET deleted = 1, update_by = ? WHERE id = ?", operator(), id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("deleted", true);
            out.put("replayed", false);
            return out;
        });
    }

    /**
     * 折算（只读）：{@code packQty × 系数 = baseQty}；传 baseQty 则反算包装数量（箱数可反查）。
     *
     * <p>系数优先级：SKU 专属行 {@code wms_sku_pack_conv(sku_id, unit_id)} → 通用户行
     * {@code sku_id = 0} → {@code wms_pack_unit.conv_rate}（V5.2 建的单位级兜底）。
     * 只做乘法折算，不改任何库存数量；缺省（不传 packUnitId）时调用方应保持原有数量口径。
     */
    public Map<String, Object> packResolve(Map<String, Object> body) {
        Long skuId = requireLong(body, "skuId", "SKU ID");
        Long unitId = requireLong(body, "packUnitId", "包装单位ID");
        BigDecimal packQty = body.get("packQty") == null ? null : dec(body, "packQty");
        BigDecimal baseQty = body.get("baseQty") == null ? null : dec(body, "baseQty");
        if (packQty == null && baseQty == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "packQty 与 baseQty 至少传一个");
        }
        ConvHit hit = resolveConv(skuId, unitId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skuId", String.valueOf(skuId));
        out.put("packUnitId", String.valueOf(unitId));
        out.put("unitCode", hit.unitCode());
        out.put("unitName", hit.unitName());
        out.put("baseUnit", hit.baseUnit());
        out.put("convRate", hit.rate());
        out.put("source", hit.source());
        if (packQty != null) {
            out.put("packQty", packQty);
            out.put("baseQty", packQty.multiply(hit.rate()).setScale(4, RoundingMode.HALF_UP));
        } else {
            out.put("baseQty", baseQty);
            out.put("packQty", baseQty.divide(hit.rate(), 4, RoundingMode.HALF_UP));
        }
        out.put("readonlyFields", List.of("convRate", "baseQty", "packQty"));
        return out;
    }

    // ==================== 序列号规则 + 生成（写 wms_sn_registry 唯一台账） ====================

    public Map<String, Object> snRulePage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendLike(where, args, "r.rule_code", str(body, "ruleCode"));
        appendLike(where, args, "r.rule_name", str(body, "ruleName"));
        appendEq(where, args, "r.status", str(body, "status"));
        if (lng(body, "skuId") != null) {
            where.append(" AND r.sku_id = ? ");
            args.add(lng(body, "skuId"));
        }
        return page("SELECT COUNT(*) FROM wms_sn_rule r" + where,
                "SELECT r.*, s.sku_code, s.sku_name FROM wms_sn_rule r "
                        + "LEFT JOIN wms_sku s ON s.id = r.sku_id" + where + " ORDER BY r.sku_id, r.id",
                args, body);
    }

    public Map<String, Object> snRuleSave(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_SNRULE_SAVE", () -> {
            Long id = lng(body, "id");
            String code = requireText(body, "ruleCode", "规则编码");
            String name = requireText(body, "ruleName", "规则名称");
            Long skuId = lng(body, "skuId") == null ? 0L : lng(body, "skuId");
            String prefix = str(body, "prefix") == null ? "SN" : str(body, "prefix").toUpperCase();
            if (!prefix.matches("[A-Z0-9]{0,16}")) {
                throw new BusinessException(BizCode.BIZ_FAIL, "前缀只能是 0~16 位大写字母或数字");
            }
            String datePart = str(body, "datePart") == null ? "NONE" : str(body, "datePart").toUpperCase();
            if (!DATE_PARTS.containsKey(datePart)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "未知日期段：" + datePart);
            }
            int seqWidth = intOr(body.get("seqWidth"), 6);
            if (seqWidth < 4 || seqWidth > 12) {
                throw new BusinessException(BizCode.BIZ_FAIL, "流水位必须在 4~12 之间");
            }
            int totalLen = intOr(body.get("totalLen"), 0);
            if (totalLen != 0 && (totalLen < 8 || totalLen > 32)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "SN 总位数只能填 0（不校验）或 8~32");
            }
            Integer checkDigit = intOr(body.get("checkDigit"), 0);
            Integer status = intOr(body.get("status"), 1);
            assertUnique("wms_sn_rule", "rule_code", code, id, "规则编码已存在：" + code);
            Map<String, Object> dup = findOne(
                    "SELECT id FROM wms_sn_rule WHERE sku_id = ? AND status = 1 AND deleted = 0", skuId);
            if (dup != null && (id == null || !String.valueOf(dup.get("id")).equals(String.valueOf(id)))) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "同一 SKU 只能启用一条 SN 规则（SKU 0 为通用兜底），请先停用旧规则");
            }
            String op = operator();
            String remark = str(body, "remark");
            if (id == null) {
                id = nextId("wms_sn_rule");
                jdbcTemplate.update("INSERT INTO wms_sn_rule (id, rule_code, rule_name, sku_id, prefix, date_part, "
                                + "seq_width, total_len, check_digit, seq_next, status, remark, create_by, update_by) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?, ?, ?)",
                        id, code, name, skuId, prefix, datePart, seqWidth, totalLen, checkDigit, status, remark, op, op);
            } else {
                jdbcTemplate.update("UPDATE wms_sn_rule SET rule_code = ?, rule_name = ?, sku_id = ?, prefix = ?, "
                                + "date_part = ?, seq_width = ?, total_len = ?, check_digit = ?, status = ?, remark = ?, "
                                + "update_by = ? WHERE id = ? AND deleted = 0",
                        code, name, skuId, prefix, datePart, seqWidth, totalLen, checkDigit, status, remark, op, id);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("ruleCode", code);
            out.put("replayed", false);
            return out;
        });
    }

    public Map<String, Object> snRuleRemove(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_SNRULE_DELETE", () -> {
            Long id = requireLong(body, "id", "规则ID");
            if (count("SELECT COUNT(*) FROM wms_sn_rule WHERE id = ? AND deleted = 0", id) == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "SN 规则不存在：" + id);
            }
            jdbcTemplate.update("UPDATE wms_sn_rule SET deleted = 1, update_by = ? WHERE id = ?", operator(), id);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(id));
            out.put("deleted", true);
            out.put("replayed", false);
            return out;
        });
    }

    /**
     * 按规则批量生成 SN 并登记到唯一台账 {@code wms_sn_registry}（status = IN_STOCK）。
     *
     * <p>{@code is_serial = 0} 的 SKU 不做生成（返回 {@code generated:false}），
     * 与「关掉序列号管理的 SKU 不产生 SN」口径一致。
     *
     * <p>流水段用 {@code wms_sn_rule.seq_next} 原子递增取号（同一事务内），
     * 生成结果不接受外部传入 SN 码，避免前端改写。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> snGenerate(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_SN_GENERATE", () -> {
            Long skuId = requireLong(body, "skuId", "SKU ID");
            Long ownerId = requireLong(body, "ownerId", "货主ID");
            Long warehouseId = requireLong(body, "warehouseId", "仓库ID");
            String docNo = str(body, "docNo");
            String batchNo = str(body, "batchNo") == null ? "" : str(body, "batchNo");
            Long locationId = lng(body, "locationId");
            int qty = intOr(body.get("qty"), 0);
            if (qty <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "生成数量必须大于 0");
            }
            if (qty > 2000) {
                throw new BusinessException(BizCode.BIZ_FAIL, "单次生成上限 2000，请分批生成");
            }
            Map<String, Object> sku = findOne("SELECT id, sku_code, is_serial FROM wms_sku WHERE id = ? AND deleted = 0", skuId);
            if (sku == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("skuId", String.valueOf(skuId));
            out.put("replayed", false);
            if (intOr(sku.get("is_serial"), 0) != 1) {
                out.put("generated", false);
                out.put("count", 0);
                out.put("snCodes", List.of());
                out.put("hint", "SKU " + sku.get("sku_code") + " 未开启序列号管理（is_serial = 0），不生成 SN");
                return out;
            }
            Map<String, Object> rule = pickRule(body, skuId);
            int seqWidth = intOr(rule.get("seq_width"), 6);
            int totalLen = intOr(rule.get("total_len"), 0);
            boolean withCheck = intOr(rule.get("check_digit"), 0) == 1;
            String dateText = dateText(String.valueOf(rule.get("date_part")));
            String prefix = rule.get("prefix") == null ? "" : String.valueOf(rule.get("prefix"));
            Long ruleId = toLong(rule.get("id"));

            jdbcTemplate.update("UPDATE wms_sn_rule SET seq_next = seq_next + ? WHERE id = ?", qty, ruleId);
            Long end = jdbcTemplate.queryForObject("SELECT seq_next FROM wms_sn_rule WHERE id = ?", Long.class, ruleId);
            long start = (end == null ? qty : end) - qty + 1;

            String op = operator();
            List<String> codes = new ArrayList<>(qty);
            for (int i = 0; i < qty; i++) {
                long seq = start + i;
                if (String.valueOf(seq).length() > seqWidth) {
                    throw new BusinessException(BizCode.BIZ_FAIL,
                            "流水位不足：seq_width = " + seqWidth + " 已被流水号 " + seq + " 撑爆，请加大流水位");
                }
                StringBuilder sb = new StringBuilder(prefix).append(dateText)
                        .append(String.format("%0" + seqWidth + "d", seq));
                if (withCheck) {
                    sb.append(mod10(sb.toString()));
                }
                String code = sb.toString();
                if (totalLen > 0 && code.length() != totalLen) {
                    throw new BusinessException(BizCode.BIZ_FAIL,
                            "SN 长度与规则 total_len 不一致：生成 " + code.length() + " 位，规则要求 " + totalLen
                                    + " 位，请调整前缀/日期段/流水位");
                }
                try {
                    jdbcTemplate.update("INSERT INTO wms_sn_registry (sn_code, owner_id, sku_id, warehouse_id, "
                                    + "location_id, batch_no, status, doc_no, create_by) VALUES (?, ?, ?, ?, ?, ?, 'IN_STOCK', ?, ?)",
                            code, ownerId, skuId, warehouseId, locationId, batchNo, docNo, op);
                } catch (DuplicateKeyException e) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "序列号重复（规则流水被回拨过）：" + code);
                }
                codes.add(code);
            }
            out.put("generated", true);
            out.put("count", codes.size());
            out.put("snCodes", codes);
            out.put("ruleCode", rule.get("rule_code"));
            out.put("seqFrom", start);
            out.put("seqTo", start + qty - 1);
            return out;
        });
    }

    /** 规则优先级：显式 ruleId / ruleCode → SKU 专属启用规则 → SKU 0 通用启用规则。 */
    private Map<String, Object> pickRule(Map<String, Object> body, Long skuId) {
        Long ruleId = lng(body, "ruleId");
        String ruleCode = str(body, "ruleCode");
        Map<String, Object> rule = null;
        if (ruleId != null) {
            rule = findOne("SELECT * FROM wms_sn_rule WHERE id = ? AND deleted = 0", ruleId);
        } else if (StringUtils.hasText(ruleCode)) {
            rule = findOne("SELECT * FROM wms_sn_rule WHERE rule_code = ? AND deleted = 0", ruleCode);
        }
        if (rule == null) {
            rule = findOne("SELECT * FROM wms_sn_rule WHERE sku_id = ? AND status = 1 AND deleted = 0 ORDER BY id LIMIT 1", skuId);
        }
        if (rule == null) {
            rule = findOne("SELECT * FROM wms_sn_rule WHERE sku_id = 0 AND status = 1 AND deleted = 0 ORDER BY id LIMIT 1");
        }
        if (rule == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "没有可用的 SN 规则：请先为 SKU 或通用兜底配置一条启用规则");
        }
        if (intOr(rule.get("status"), 0) != 1) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SN 规则已停用：" + rule.get("rule_code"));
        }
        return rule;
    }

    // ==================== 组织范围（当前用户 / 指定用户） ====================

    /** 当前用户组织范围（fail-closed：无授权行即无可见组织）。 */
    public OrgScope currentOrgScope() {
        return scopeOf(UserContext.getUsername());
    }

    /**
     * 指定用户的组织范围：{@code username} 为空或超管 → ALL（不限制）；
     * 其余按 {@code sys_user_org} 授权行，空集即无组织可见。
     */
    public OrgScope scopeOf(String username) {
        Long defaultOrgId = defaultOrgId();
        if (!StringUtils.hasText(username)) {
            return new OrgScope(null, defaultOrgId);
        }
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM sys_user WHERE username = ? AND deleted = 0", Long.class, username);
        if (userIds.isEmpty()) {
            return new OrgScope(new LinkedHashSet<>(), defaultOrgId);
        }
        Long userId = userIds.get(0);
        if (isAdmin(userId)) {
            return new OrgScope(null, defaultOrgId);
        }
        List<Long> orgIds = jdbcTemplate.queryForList(
                "SELECT org_id FROM sys_user_org WHERE user_id = ? AND deleted = 0 ORDER BY org_id", Long.class, userId);
        Set<Long> allowed = new LinkedHashSet<>();
        for (Long orgId : orgIds) {
            if (count("SELECT COUNT(*) FROM wms_org WHERE id = ? AND deleted = 0 AND status = 1", orgId) > 0) {
                allowed.add(orgId);
            }
        }
        return new OrgScope(allowed, defaultOrgId);
    }

    public Long defaultOrgId() {
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM wms_org WHERE is_default = 1 AND deleted = 0 ORDER BY id LIMIT 1", Long.class);
        return ids.isEmpty() ? null : ids.get(0);
    }

    private boolean isAdmin(Long userId) {
        return count("SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id "
                + "WHERE ur.user_id = ? AND r.deleted = 0 AND (r.role_key = 'admin' OR r.id = 1)", userId) > 0;
    }

    /**
     * 组织范围。
     *
     * @param allowed      可见组织集合；{@code null} 表示不限制（超管/后台系统态）
     * @param defaultOrgId 默认组织ID（单据 org_id 为空的归属）
     */
    public record OrgScope(Set<Long> allowed, Long defaultOrgId) {

        public boolean restricted() {
            return allowed != null;
        }

        public Map<String, Object> toView() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("mode", restricted() ? "SCOPED" : "ALL");
            out.put("orgIds", restricted()
                    ? allowed.stream().map(String::valueOf).sorted().toList()
                    : List.of());
            out.put("defaultOrgId", defaultOrgId == null ? null : String.valueOf(defaultOrgId));
            out.put("nullOrgAsDefault", defaultOrgId != null
                    && (!restricted() || allowed.contains(defaultOrgId)));
            return out;
        }
    }

    /** 换算命中结果 */
    public record ConvHit(Long unitId, String unitCode, String unitName, String baseUnit,
                          BigDecimal rate, String source) {
    }

    /**
     * 取某 SKU 的某包装单位换算系数（SKU 专属 → SKU 0 通用 → 单位自身系数）。
     *
     * <p>入库/出库服务折算时也应保持同一优先级，避免同一 SKU 两个域算出不同基本数量。
     */
    public ConvHit resolveConv(Long skuId, Long unitId) {
        Map<String, Object> unit = findOne(
                "SELECT id, unit_code, unit_name, base_unit, conv_rate FROM wms_pack_unit WHERE id = ? AND deleted = 0", unitId);
        if (unit == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "包装单位不存在：" + unitId);
        }
        Map<String, Object> hit = findOne("SELECT * FROM wms_sku_pack_conv "
                + "WHERE sku_id = ? AND unit_id = ? AND status = 1 AND deleted = 0", skuId, unitId);
        String source = "SKU";
        if (hit == null) {
            hit = findOne("SELECT * FROM wms_sku_pack_conv "
                    + "WHERE sku_id = 0 AND unit_id = ? AND status = 1 AND deleted = 0", unitId);
            source = "GLOBAL";
        }
        if (hit != null) {
            return new ConvHit(unitId,
                    hit.get("unit_code") == null ? String.valueOf(unit.get("unit_code")) : String.valueOf(hit.get("unit_code")),
                    hit.get("unit_name") == null ? String.valueOf(unit.get("unit_name")) : String.valueOf(hit.get("unit_name")),
                    hit.get("base_unit") == null ? "件" : String.valueOf(hit.get("base_unit")),
                    dec(hit, "conv_rate"), source);
        }
        return new ConvHit(unitId, String.valueOf(unit.get("unit_code")), String.valueOf(unit.get("unit_name")),
                unit.get("base_unit") == null ? "件" : String.valueOf(unit.get("base_unit")),
                dec(unit, "conv_rate"), "UNIT");
    }

    // ==================== 组织过滤条件（fail-closed 的核心） ====================

    /**
     * 往 where 里追加组织条件。
     *
     * <p>三种情形：
     * <ol>
     *   <li>显式指定 orgId：越权 → {@code 1 = 0}（空集，不抛异常）；有权 → {@code org_id = ? OR (org_id IS NULL AND ? 是默认组织)}；</li>
     *   <li>未指定且不限制：不加条件；</li>
     *   <li>未指定且受限：{@code org_id IN (授权集合)}，默认组织在授权集合里时再并上 {@code org_id IS NULL}；
     *       授权集合为空 → {@code 1 = 0}。</li>
     * </ol>
     */
    private void appendOrgCondition(StringBuilder where, List<Object> args, OrgScope scope, Long requestedOrgId) {
        if (requestedOrgId != null) {
            if (scope.restricted() && !scope.allowed().contains(requestedOrgId)) {
                where.append(" AND 1 = 0 ");
                return;
            }
            boolean nullMatches = scope.defaultOrgId() != null && scope.defaultOrgId().equals(requestedOrgId);
            if (nullMatches) {
                where.append(" AND (org_id = ? OR org_id IS NULL) ");
                args.add(requestedOrgId);
            } else {
                where.append(" AND org_id = ? ");
                args.add(requestedOrgId);
            }
            return;
        }
        if (!scope.restricted()) {
            return;
        }
        if (scope.allowed().isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND (org_id IN (").append(marks(scope.allowed().size())).append(") ");
        args.addAll(scope.allowed());
        if (scope.defaultOrgId() != null && scope.allowed().contains(scope.defaultOrgId())) {
            where.append(" OR org_id IS NULL ");
        }
        where.append(") ");
    }

    // ==================== 通用工具 ====================

    /**
     * 写端点幂等包装：requestId 必填，重放直接回放上次结果（{@code replayed:true}）。
     * 业务失败时清掉占位行，用户可原键重试。
     */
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

    private Map<String, Object> page(String countSql, String querySql, List<Object> args, Map<String, Object> body) {
        Integer total = jdbcTemplate.queryForObject(countSql, Integer.class, args.toArray());
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize);
        pageArgs.add((pageNum - 1) * pageSize);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", stringifyIds(rows(querySql + " LIMIT ? OFFSET ?", pageArgs.toArray())));
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> asRecords(Map<String, Object> page) {
        Object records = page.get("records");
        return records instanceof List<?> list ? (List<Map<String, Object>>) list : new ArrayList<>();
    }

    private Map<String, Object> findOne(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return jdbcTemplate.queryForList(sql, args);
    }

    private int count(String sql, Object... args) {
        Integer n = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    /** 主键：新表用 84 段位（雪花 ID 会超 2^53，前端只认字符串；这里用 DB 段位便于对数）。 */
    private Long nextId(String table) {
        Long max = jdbcTemplate.queryForObject("SELECT IFNULL(MAX(id), 840000) FROM " + table, Long.class);
        return (max == null ? 840000L : max) + 1;
    }

    private void assertUnique(String table, String column, String value, Long id, String msg) {
        Map<String, Object> hit = findOne("SELECT id FROM " + table + " WHERE " + column + " = ? AND deleted = 0", value);
        if (hit != null && (id == null || !String.valueOf(hit.get("id")).equals(String.valueOf(id)))) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg);
        }
    }

    private static String marks(int n) {
        return String.join(",", java.util.Collections.nCopies(n, "?"));
    }

    private static void appendLike(StringBuilder where, List<Object> args, String column, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        where.append(" AND ").append(column).append(" LIKE ? ");
        args.add("%" + value.trim() + "%");
    }

    private static void appendEq(StringBuilder where, List<Object> args, String column, String value) {
        if (!StringUtils.hasText(value)) {
            return;
        }
        where.append(" AND ").append(column).append(" = ? ");
        args.add(value.trim());
    }

    private static String dateText(String datePart) {
        LocalDate today = LocalDate.now();
        return switch (datePart == null ? "NONE" : datePart) {
            case "YYMMDD" -> today.format(DateTimeFormatter.ofPattern("yyMMdd"));
            case "YYYYMMDD" -> today.format(DateTimeFormatter.ofPattern("yyyyMMdd"));
            case "YYMM" -> today.format(DateTimeFormatter.ofPattern("yyMM"));
            default -> "";
        };
    }

    /** MOD10 校验位：自右向左奇数位 ×3、偶数位 ×1，和为 10 的倍数。 */
    static char mod10(String body) {
        int sum = 0;
        int weight = 3;
        for (int i = body.length() - 1; i >= 0; i--) {
            char c = body.charAt(i);
            if (c < '0' || c > '9') {
                weight = weight == 3 ? 1 : 3;
                continue;
            }
            sum += (c - '0') * weight;
            weight = weight == 3 ? 1 : 3;
        }
        return (char) ('0' + (10 - sum % 10) % 10);
    }

    /** 列名 snake_case → camelCase；id / *_id 一律字符串化（雪花与自增混用，JS 只有 53 位精度）。 */
    private static Map<String, Object> stringifyIds(Map<String, Object> src) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : src.entrySet()) {
            String k = camel(e.getKey());
            Object v = e.getValue();
            out.put(k, v != null && ("id".equals(k) || k.endsWith("Id")) ? String.valueOf(v) : v);
        }
        return out;
    }

    private static List<Map<String, Object>> stringifyIds(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            out.add(stringifyIds(r));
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

    private static int pageNum(Map<String, Object> body) {
        Integer n = intOr(body.get("pageNum"), 1);
        return n < 1 ? 1 : n;
    }

    private static int pageSize(Map<String, Object> body) {
        Integer n = intOr(body.get("pageSize"), 20);
        return n < 1 ? 20 : Math.min(n, 200);
    }

    private static int intOr(Object o, int def) {
        if (o == null || String.valueOf(o).isBlank()) {
            return def;
        }
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            return def;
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
            throw new BusinessException(BizCode.BIZ_FAIL, msg + "不能为空");
        }
        return v;
    }

    private static String str(Map<String, Object> body, String key) {
        Object v = body.get(key);
        return v == null ? null : String.valueOf(v).trim();
    }

    private static String requireText(Map<String, Object> body, String key, String msg) {
        String v = str(body, key);
        if (!StringUtils.hasText(v)) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg + "不能为空");
        }
        return v;
    }

    private static BigDecimal dec(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, key + " 必须是数字");
        }
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }
}
