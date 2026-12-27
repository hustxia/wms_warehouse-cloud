package com.wms_warehouse.pda.service;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.1 F-03：扫码防错四重校验（SKU / 库位 / 批次 / 数量）。
 * 只读主库主数据与单据明细，任何不符立即以 40001 拒绝，不写任何业务数据。
 */
@Service
public class PdaScanService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> verify(String action, Long orderId, Long taskId,
                                      String skuBarcode, String locationCode, String batchNo, BigDecimal qty) {
        if (action == null || action.isBlank()) {
            throw err("作业类型不能为空");
        }
        Map<String, Object> sku = lookupSku(skuBarcode);
        Long skuId = ((Number) sku.get("id")).longValue();
        Long locationId = locationCode == null || locationCode.isBlank() ? null : lookupLocation(locationCode);
        BigDecimal needQty = qty == null ? BigDecimal.ZERO : qty;
        if (needQty.compareTo(BigDecimal.ZERO) <= 0) {
            throw err("数量必须大于 0");
        }

        String act = action.toUpperCase();
        Map<String, Object> expected;
        BigDecimal remainQty;
        switch (act) {
            case "RECEIVE" -> {
                expected = findItem("wms_inbound_order_item", orderId, skuId);
                remainQty = dec(expected.get("expected_qty")).subtract(dec(expected.get("received_qty")));
            }
            case "PUTAWAY" -> {
                expected = findItem("wms_inbound_order_item", orderId, skuId);
                remainQty = dec(expected.get("received_qty")).subtract(dec(expected.get("putaway_qty")));
            }
            case "PICK" -> {
                expected = findPickTask(taskId, orderId, skuId);
                remainQty = dec(expected.get("task_qty")).subtract(dec(expected.get("picked_qty")));
            }
            case "CHECK", "SHIP" -> {
                expected = findItem("wms_outbound_order_item", orderId, skuId);
                remainQty = dec(expected.get("picked_qty"));
            }
            default -> throw err("不支持的扫码作业类型：" + action);
        }

        // 1) SKU 已由 findItem/findPickTask 按 skuId 精确匹配；不匹配会抛「SKU 不属于本单」
        // 2) 库位校验
        Object expectedLocation = expected.get("location_id");
        if (locationId != null && expectedLocation != null
                && locationId.longValue() != ((Number) expectedLocation).longValue()) {
            throw err("库位不符：要求 " + expectedLocation + "，扫到 " + locationCode);
        }
        if (("PICK".equals(act) || "PUTAWAY".equals(act)) && expectedLocation == null) {
            throw err("作业未指定库位");
        }
        // 3) 批次校验
        Object expectedBatch = expected.get("batch_no");
        if (batchNo != null && !batchNo.isBlank()
                && expectedBatch != null && !String.valueOf(expectedBatch).isBlank()
                && !String.valueOf(expectedBatch).equals(batchNo.trim())) {
            throw err("批次不符：要求 " + expectedBatch + "，扫到 " + batchNo);
        }
        // 4) 数量校验
        if (needQty.compareTo(remainQty) > 0) {
            throw err("数量超出剩余：剩余 " + remainQty.stripTrailingZeros().toPlainString() + "，提交 " + needQty.toPlainString());
        }

        Map<String, Object> matched = new LinkedHashMap<>();
        matched.put("itemId", String.valueOf(expected.get("id")));
        matched.put("skuId", String.valueOf(skuId));
        matched.put("skuCode", sku.get("sku_code"));
        matched.put("skuName", sku.get("sku_name"));
        matched.put("locationId", expectedLocation == null ? null : String.valueOf(expectedLocation));
        matched.put("batchNo", expectedBatch == null ? null : String.valueOf(expectedBatch));
        matched.put("remainQty", remainQty.stripTrailingZeros().toPlainString());
        return matched;
    }

    public Map<String, Object> lookupSku(String code) {
        if (code == null || code.isBlank()) {
            throw err("SKU 条码不能为空");
        }
        String key = code.trim();
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, sku_code, sku_name, barcode FROM wms_sku WHERE deleted=0 AND (barcode=? OR sku_code=?) LIMIT 1",
                key, key);
        if (rows.isEmpty()) {
            throw err("未知 SKU 条码：" + key);
        }
        return rows.get(0);
    }

    public Long lookupLocation(String code) {
        List<Long> rows = jdbcTemplate.queryForList(
                "SELECT id FROM wms_location WHERE deleted=0 AND location_code=? LIMIT 1", Long.class, code.trim());
        if (rows.isEmpty()) {
            throw err("未知库位码：" + code);
        }
        return rows.get(0);
    }

    private Map<String, Object> findItem(String table, Long orderId, Long skuId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM " + table + " WHERE deleted=0 AND order_id=? AND sku_id=? LIMIT 1", orderId, skuId);
        if (rows.isEmpty()) {
            throw err("SKU 不属于本单");
        }
        return rows.get(0);
    }

    private Map<String, Object> findPickTask(Long taskId, Long orderId, Long skuId) {
        if (taskId == null) {
            throw err("拣货任务ID不能为空");
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_pick_task WHERE deleted=0 AND id=? AND sku_id=? "
                        + "AND (? IS NULL OR order_id=?) LIMIT 1", taskId, skuId, orderId, orderId);
        if (rows.isEmpty()) {
            throw err("SKU 不属于本拣货任务");
        }
        return rows.get(0);
    }

    private static BigDecimal dec(Object o) {
        return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o));
    }

    private static BusinessException err(String msg) {
        return new BusinessException(BizCode.FIELD_READONLY, msg);
    }
}
