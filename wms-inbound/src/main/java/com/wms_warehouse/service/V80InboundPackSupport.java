package com.wms_warehouse.service;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V8.0 M1-11 包装单位换算 —— 入库侧折算支撑（<b>只读</b>）。
 *
 * <p><b>为什么不改收货主流程</b>：{@code WmsInboundBizServiceImpl.receive} 的既有口径是
 * 「数量即基本单位数量」，一旦默认就去折箱数，所有现存调用方（含 e2e 断言 3 箱 → 3 件）
 * 会集体改口径。因此本版只提供<b>显式折算</b>能力：调用方必须同时传 {@code packQty} 与
 * {@code packUnitId} 才折算，缺省返回原数量，行为与现状完全一致。接入点见设计文档
 * 「待接入钩子 H-1」。
 *
 * <p><b>不改库存数量</b>：本类只算数，不写 {@code wms_inventory}，也不写流水；
 * 真正落库存仍只经 {@code InventoryCoreService}。
 *
 * <p><b>系数口径与 wms-master 一致</b>：SKU 专属行 → SKU 0 通用行 → {@code wms_pack_unit.conv_rate}，
 * 三档优先级写死在两处会漂，改动时必须同步 {@code V80MasterService#resolveConv}。
 */
@Service
public class V80InboundPackSupport {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 折算预览：{@code packQty × 系数 = baseQty}，同时给出反查箱数，便于收货界面双向显示。
     *
     * <p>前端不可改写 {@code convRate} / {@code baseQty}（业务字段双层只读）。
     */
    public Map<String, Object> preview(Map<String, Object> body) {
        Long skuId = requireLong(body, "skuId", "SKU ID");
        Long packUnitId = requireLong(body, "packUnitId", "包装单位ID");
        BigDecimal packQty = dec(body.get("packQty"));
        if (packQty == null || packQty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "packQty 必须大于 0（不传 packQty 请走既有收货口径）");
        }
        ConvHit hit = resolveConv(skuId, packUnitId);
        BigDecimal baseQty = packQty.multiply(hit.rate()).setScale(4, RoundingMode.HALF_UP);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skuId", String.valueOf(skuId));
        out.put("packUnitId", String.valueOf(packUnitId));
        out.put("unitCode", hit.unitCode());
        out.put("unitName", hit.unitName());
        out.put("baseUnit", hit.baseUnit());
        out.put("convRate", hit.rate());
        out.put("source", hit.source());
        out.put("packQty", packQty);
        out.put("baseQty", baseQty);
        out.put("receiptHint", packQty.stripTrailingZeros().toPlainString() + " " + hit.unitName()
                + " = " + baseQty.stripTrailingZeros().toPlainString() + " " + hit.baseUnit()
                + "（1 " + hit.unitName() + " = " + hit.rate().stripTrailingZeros().toPlainString() + " " + hit.baseUnit() + "）");
        out.put("readonlyFields", List.of("convRate", "baseQty"));
        return out;
    }

    /** 某 SKU 可用的换算行（SKU 专属在前，SKU 0 通用在后）。 */
    public List<Map<String, Object>> convList(Long skuId) {
        if (skuId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "skuId 不能为空");
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT c.id, c.sku_id, c.unit_id, c.unit_code, c.unit_name, c.base_unit, c.conv_rate, c.status "
                        + "FROM wms_sku_pack_conv c WHERE c.sku_id IN (?, 0) AND c.status = 1 AND c.deleted = 0 "
                        + "ORDER BY c.sku_id DESC, c.unit_id", skuId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", str(r.get("id")));
            m.put("skuId", str(r.get("sku_id")));
            m.put("unitId", str(r.get("unit_id")));
            m.put("unitCode", r.get("unit_code"));
            m.put("unitName", r.get("unit_name"));
            m.put("baseUnit", r.get("base_unit"));
            m.put("convRate", r.get("conv_rate"));
            m.put("scope", Long.valueOf(0L).equals(toLong(r.get("sku_id"))) ? "GLOBAL" : "SKU");
            out.add(m);
        }
        return out;
    }

    /**
     * 收货数量折算入口（<b>待接入主流程</b>）。
     *
     * <p>语义：只有 {@code packQty} 与 {@code packUnitId} 都显式传入才折算，
     * 否则原样返回 {@code qty}——保证「不传就是老行为」，接入时无需改既有断言。
     *
     * <p>接入点：{@code WmsInboundBizServiceImpl#receive} 中把明细 qty 交给
     * {@code InventoryCoreService} 之前那一行（见设计文档「待接入钩子 H-1」）。
     * 本版<b>未接线</b>，方法独立可用。
     */
    public BigDecimal resolveReceiveQty(Long skuId, BigDecimal qty, BigDecimal packQty, Long packUnitId) {
        if (packQty == null || packUnitId == null) {
            return qty;
        }
        ConvHit hit = resolveConv(skuId, packUnitId);
        return packQty.multiply(hit.rate()).setScale(4, RoundingMode.HALF_UP);
    }

    /** 系数优先级：SKU 专属 → SKU 0 通用 → 单位自身（与 V80MasterService#resolveConv 同口径）。 */
    public ConvHit resolveConv(Long skuId, Long packUnitId) {
        Map<String, Object> unit = findOne(
                "SELECT id, unit_code, unit_name, base_unit, conv_rate FROM wms_pack_unit WHERE id = ? AND deleted = 0", packUnitId);
        if (unit == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "包装单位不存在：" + packUnitId);
        }
        Map<String, Object> hit = findOne("SELECT * FROM wms_sku_pack_conv "
                + "WHERE sku_id = ? AND unit_id = ? AND status = 1 AND deleted = 0", skuId, packUnitId);
        String source = "SKU";
        if (hit == null) {
            hit = findOne("SELECT * FROM wms_sku_pack_conv WHERE sku_id = 0 AND unit_id = ? AND status = 1 AND deleted = 0", packUnitId);
            source = "GLOBAL";
        }
        if (hit != null) {
            return new ConvHit(packUnitId,
                    hit.get("unit_code") == null ? text(unit.get("unit_code")) : text(hit.get("unit_code")),
                    hit.get("unit_name") == null ? text(unit.get("unit_name")) : text(hit.get("unit_name")),
                    hit.get("base_unit") == null ? "件" : text(hit.get("base_unit")),
                    dec(hit.get("conv_rate")), source);
        }
        return new ConvHit(packUnitId, text(unit.get("unit_code")), text(unit.get("unit_name")),
                unit.get("base_unit") == null ? "件" : text(unit.get("base_unit")),
                dec(unit.get("conv_rate")), "UNIT");
    }

    /** 换算命中结果 */
    public record ConvHit(Long unitId, String unitCode, String unitName, String baseUnit,
                          BigDecimal rate, String source) {
    }

    private Map<String, Object> findOne(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private static String text(Object o) {
        return o == null ? null : String.valueOf(o);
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

    private static Long requireLong(Map<String, Object> body, String key, String msg) {
        Long v = toLong(body.get(key));
        if (v == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg + "不能为空");
        }
        return v;
    }

    private static BigDecimal dec(Object o) {
        if (o == null || !StringUtils.hasText(String.valueOf(o))) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(o).trim());
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "数值格式不正确：" + o);
        }
    }
}
