package com.wms_warehouse.service;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * V8.0 M10-8 序列号分配与拣货/复核校验（出库侧）。
 *
 * <p><b>唯一台账</b>：SN 只存在 {@code wms_sn_registry}（V4.0 建表），本版不另建 SN 台账。
 * 分配只是把在库 SN 的 {@code doc_no} 绑到单据上，<b>不改 status</b>——出库主流程
 * 在发运时才把 SN 置为 OUTBOUND，本版不碰那条状态机。
 *
 * <p><b>不改库存数量</b>：本服务不写 {@code wms_inventory}、不写库存流水，
 * 拣货扣减仍只经 {@code InventoryCoreService}。
 *
 * <p><b>is_serial 口径</b>：{@code wms_sku.is_serial = 0} 的 SKU 不分配 SN、校验直接放行
 * （提示「未开启序列号管理」）；{@code is_serial = 1} 时少扫一律拦截。
 *
 * <p><b>幂等</b>：分配是写端点，以请求自带 {@code requestId} 为幂等键，重放回放上次结果；
 * 校验是只读端点，不需要幂等键。
 */
@Service
public class V80OutboundSnService {

    /** 校验阶段：拣货 / 复核 */
    private static final Map<String, String> STAGES = new LinkedHashMap<>();

    static {
        STAGES.put("PICK", "拣货");
        STAGES.put("CHECK", "复核");
    }

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== 分配 ====================

    /**
     * 为单据分配 SN（从在库池里按 SKU + 货主 + 仓库取 {@code IN_STOCK} 的 SN 绑到 doc_no）。
     *
     * <p>可用量不足时<b>整单失败</b>而不是部分分配：部分分配会让「拣了 3 件只有 2 个 SN」
     * 这种中间态流到复核环节，复核再拦一次反而更难解释。
     */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> allocate(Map<String, Object> body, String requestId) {
        return write(requestId, "V80_SN_ALLOCATE", () -> {
            Long skuId = requireLong(body, "skuId", "SKU ID");
            Long ownerId = requireLong(body, "ownerId", "货主ID");
            Long warehouseId = lng(body, "warehouseId");
            String docNo = requireText(body, "docNo", "单据号");
            int qty = intOr(body.get("qty"), 0);
            if (qty <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "分配数量必须大于 0");
            }
            if (qty > 2000) {
                throw new BusinessException(BizCode.BIZ_FAIL, "单次分配上限 2000，请分批分配");
            }
            Map<String, Object> sku = findOne("SELECT id, sku_code, is_serial FROM wms_sku WHERE id = ? AND deleted = 0", skuId);
            if (sku == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("skuId", String.valueOf(skuId));
            out.put("docNo", docNo);
            out.put("replayed", false);
            if (intOr(sku.get("is_serial"), 0) != 1) {
                out.put("allocated", false);
                out.put("qty", 0);
                out.put("snCodes", List.of());
                out.put("hint", "SKU " + sku.get("sku_code") + " 未开启序列号管理（is_serial = 0），不分配 SN");
                return out;
            }
            StringBuilder sql = new StringBuilder("SELECT id, sn_code FROM wms_sn_registry "
                    + "WHERE deleted = 0 AND status = 'IN_STOCK' AND sku_id = ? AND owner_id = ? "
                    + "AND (doc_no IS NULL OR doc_no = '' OR doc_no = ?) ");
            List<Object> args = new ArrayList<>();
            args.add(skuId);
            args.add(ownerId);
            args.add(docNo);
            if (warehouseId != null) {
                sql.append(" AND warehouse_id = ? ");
                args.add(warehouseId);
            }
            sql.append(" ORDER BY id LIMIT ? ");
            args.add(qty);
            List<Map<String, Object>> candidates = jdbcTemplate.queryForList(sql.toString(), args.toArray());
            if (candidates.size() < qty) {
                throw new BusinessException(BizCode.BIZ_FAIL, "在库 SN 不足：需要 " + qty
                        + " 个，可用 " + candidates.size() + " 个（SKU " + sku.get("sku_code") + "，货主 " + ownerId + "）");
            }
            String op = operator();
            List<String> codes = new ArrayList<>(qty);
            for (Map<String, Object> row : candidates) {
                jdbcTemplate.update("UPDATE wms_sn_registry SET doc_no = ?, update_by = ? WHERE id = ?",
                        docNo, op, row.get("id"));
                codes.add(String.valueOf(row.get("sn_code")));
            }
            out.put("allocated", true);
            out.put("qty", codes.size());
            out.put("snCodes", codes);
            return out;
        });
    }

    // ==================== 拣货 / 复核校验 ====================

    /**
     * 拣货/复核 SN 校验（只读，独立可用）。
     *
     * <p>拦截规则（{@code is_serial = 1} 时）：
     * <ol>
     *   <li>扫到的 SN 有重复值 → 拦截（重复扫同一个码当两件是最常见的错扫）；</li>
     *   <li>实扫数量 &lt; 应扫数量 → 拦截「少扫」（本版明确要求：开启序列号后少扫必须拦）；</li>
     *   <li>实扫数量 &gt; 应扫数量 → 拦截（多扫同样是错扫，静默放行会让台账多记）；</li>
     *   <li>SN 未登记 / 不属于该 SKU / 已作废 / 已绑给别的单据 → 拦截。</li>
     * </ol>
     * 校验通过返回 {@code passed:true}；拦截一律以业务错误码 40000 抛出，前端按业务提示展示。
     */
    public Map<String, Object> verify(Map<String, Object> body) {
        Long skuId = requireLong(body, "skuId", "SKU ID");
        int qty = intOr(body.get("qty"), 0);
        if (qty <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "应扫数量（qty）必须大于 0");
        }
        String stage = str(body.get("stage")) == null ? "PICK" : str(body.get("stage")).toUpperCase();
        if (!STAGES.containsKey(stage)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "未知校验阶段：" + stage);
        }
        String docNo = str(body.get("docNo"));
        List<String> snCodes = normalize(collectCodes(body.get("snCodes")));
        Map<String, Object> sku = findOne("SELECT id, sku_code, is_serial FROM wms_sku WHERE id = ? AND deleted = 0", skuId);
        if (sku == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("stage", stage);
        out.put("stageLabel", STAGES.get(stage));
        out.put("skuId", String.valueOf(skuId));
        out.put("docNo", docNo);
        if (intOr(sku.get("is_serial"), 0) != 1) {
            out.put("passed", true);
            out.put("required", 0);
            out.put("scanned", snCodes.size());
            out.put("hint", "SKU " + sku.get("sku_code") + " 未开启序列号管理（is_serial = 0），跳过 SN 校验");
            return out;
        }
        Set<String> unique = new LinkedHashSet<>(snCodes);
        if (unique.size() != snCodes.size()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SN 重复扫描：" + duplicateOf(snCodes));
        }
        if (snCodes.size() < qty) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SN 少扫：应扫 " + qty + " 个，实扫 " + snCodes.size()
                    + " 个，缺 " + (qty - snCodes.size()) + " 个");
        }
        if (snCodes.size() > qty) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SN 多扫：应扫 " + qty + " 个，实扫 " + snCodes.size() + " 个");
        }
        for (String sn : snCodes) {
            Map<String, Object> row = findOne(
                    "SELECT id, sn_code, sku_id, status, doc_no FROM wms_sn_registry WHERE sn_code = ? AND deleted = 0", sn);
            if (row == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "SN 未登记：" + sn);
            }
            if (!String.valueOf(skuId).equals(String.valueOf(row.get("sku_id")))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "SN " + sn + " 不属于 SKU " + sku.get("sku_code"));
            }
            String status = row.get("status") == null ? "" : String.valueOf(row.get("status"));
            if ("VOID".equals(status)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "SN " + sn + " 已作废");
            }
            Object boundDoc = row.get("doc_no");
            if (docNo != null && boundDoc != null && !String.valueOf(boundDoc).isBlank()
                    && !docNo.equals(String.valueOf(boundDoc))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "SN " + sn + " 已绑定单据 " + boundDoc + "，不能用于 " + docNo);
            }
        }
        out.put("passed", true);
        out.put("required", qty);
        out.put("scanned", snCodes.size());
        out.put("snCodes", snCodes);
        return out;
    }

    /** 某单据已分配的 SN（前端回显 + 复核页对账用）。 */
    public List<Map<String, Object>> allocatedList(String docNo, Long skuId) {
        if (!StringUtils.hasText(docNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "docNo 不能为空");
        }
        StringBuilder sql = new StringBuilder("SELECT id, sn_code, sku_id, owner_id, warehouse_id, status, doc_no "
                + "FROM wms_sn_registry WHERE deleted = 0 AND doc_no = ? ");
        List<Object> args = new ArrayList<>();
        args.add(docNo);
        if (skuId != null) {
            sql.append(" AND sku_id = ? ");
            args.add(skuId);
        }
        sql.append(" ORDER BY id");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql.toString(), args.toArray());
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", str(r.get("id")));
            m.put("snCode", r.get("sn_code"));
            m.put("skuId", str(r.get("sku_id")));
            m.put("ownerId", str(r.get("owner_id")));
            m.put("warehouseId", str(r.get("warehouse_id")));
            m.put("status", r.get("status"));
            m.put("docNo", r.get("doc_no"));
            out.add(m);
        }
        return out;
    }

    // ==================== 工具 ====================

    /** 写端点幂等包装：requestId 必填，重放回放上次结果（{@code replayed:true}）。 */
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

    @SuppressWarnings("unchecked")
    private static List<String> collectCodes(Object raw) {
        List<String> codes = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o != null) {
                    codes.add(String.valueOf(o));
                }
            }
        } else if (raw != null && StringUtils.hasText(String.valueOf(raw))) {
            for (String s : String.valueOf(raw).split("[,\\s;]+")) {
                codes.add(s);
            }
        }
        return codes;
    }

    private static List<String> normalize(List<String> codes) {
        List<String> out = new ArrayList<>();
        for (String c : codes) {
            String v = c == null ? "" : c.trim();
            if (!v.isEmpty()) {
                out.add(v);
            }
        }
        return out;
    }

    private static String duplicateOf(List<String> codes) {
        Set<String> seen = new LinkedHashSet<>();
        for (String c : codes) {
            if (!seen.add(c)) {
                return c;
            }
        }
        return "";
    }

    private Map<String, Object> findOne(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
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

    private static String requireText(Map<String, Object> body, String key, String msg) {
        String v = body.get(key) == null ? null : String.valueOf(body.get(key)).trim();
        if (!StringUtils.hasText(v)) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg + "不能为空");
        }
        return v;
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

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }
}
