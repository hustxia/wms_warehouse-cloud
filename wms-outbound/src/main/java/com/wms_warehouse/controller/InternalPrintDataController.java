package com.wms_warehouse.controller;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.3 F-03 打印取数：把单据真实字段交给打标签服务渲染。
 *
 * <p>字段在这里组装而不是让前端传：前端传字段等于「打印内容由页面决定」，
 * 换一个页面打同一张单就可能打出不同的东西，追溯时无法解释。
 * 用 JdbcTemplate 而非实体，是因为这些单表分属不同实体且只读，不需要为了打印再造一套 DTO。
 */
@RestController
public class InternalPrintDataController {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @GetMapping("/internal/print/data")
    public Result<Map<String, Object>> data(@RequestParam("docType") String docType,
                                            @RequestParam("docId") Long docId) {
        Map<String, Object> fields;
        switch (docType.toUpperCase()) {
            case "OUTBOUND":
                fields = outbound(docId);
                break;
            case "PACKAGE":
                fields = packageData(docId);
                break;
            case "SHIPMENT":
                fields = shipment(docId);
                break;
            default:
                throw new BusinessException(BizCode.BIZ_FAIL, "出库域不支持的单据类型：" + docType);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("docType", docType.toUpperCase());
        out.put("docId", String.valueOf(docId));
        out.put("fields", fields);
        return Result.ok(out);
    }

    private Map<String, Object> outbound(Long docId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT order_no, order_type, status, ref_no, carrier, tracking_no, warehouse_id, owner_id,"
                        + " customer_id, priority, created_at FROM wms_outbound_order WHERE id = ? AND deleted = 0", docId);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + docId);
        }
        Map<String, Object> order = rows.get(0);
        Map<String, Object> totals = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS line_count, COALESCE(SUM(order_qty),0) AS total_qty,"
                        + " COALESCE(SUM(shipped_qty),0) AS shipped_qty"
                        + " FROM wms_outbound_order_item WHERE order_id = ? AND deleted = 0", docId);
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT sku_id, order_qty, shipped_qty FROM wms_outbound_order_item"
                        + " WHERE order_id = ? AND deleted = 0 ORDER BY line_no LIMIT 5", docId);
        StringBuilder summary = new StringBuilder();
        for (Map<String, Object> item : items) {
            if (summary.length() > 0) {
                summary.append(" / ");
            }
            summary.append(item.get("sku_id")).append("×").append(item.get("order_qty"));
        }
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("orderNo", order.get("order_no"));
        f.put("orderType", order.get("order_type"));
        f.put("status", order.get("status"));
        f.put("refNo", order.get("ref_no"));
        f.put("carrier", order.get("carrier"));
        f.put("trackingNo", order.get("tracking_no"));
        f.put("warehouseId", order.get("warehouse_id"));
        f.put("ownerId", order.get("owner_id"));
        f.put("customerId", order.get("customer_id"));
        f.put("priority", order.get("priority"));
        f.put("createdAt", String.valueOf(order.get("created_at")));
        f.put("lineCount", totals.get("line_count"));
        f.put("totalQty", totals.get("total_qty"));
        f.put("shippedQty", totals.get("shipped_qty"));
        f.put("skuSummary", summary.toString());
        return f;
    }

    private Map<String, Object> packageData(Long docId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT package_no, order_id, order_no, theory_weight, actual_weight, status, operator"
                        + " FROM wms_package WHERE id = ? AND deleted = 0", docId);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "包裹不存在：" + docId);
        }
        Map<String, Object> p = rows.get(0);
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("packageNo", p.get("package_no"));
        f.put("orderNo", p.get("order_no"));
        f.put("theoryWeight", p.get("theory_weight"));
        f.put("actualWeight", p.get("actual_weight"));
        f.put("status", p.get("status"));
        f.put("operator", p.get("operator"));
        return f;
    }

    private Map<String, Object> shipment(Long docId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT shipment_no, order_id, carrier, tracking_no, package_count, status, shipped_at"
                        + " FROM wms_shipment WHERE id = ?", docId);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "发运单不存在：" + docId);
        }
        Map<String, Object> s = rows.get(0);
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("shipmentNo", s.get("shipment_no"));
        f.put("orderId", s.get("order_id"));
        f.put("carrier", s.get("carrier"));
        f.put("trackingNo", s.get("tracking_no"));
        f.put("packageCount", s.get("package_count"));
        f.put("status", s.get("status"));
        f.put("shippedAt", String.valueOf(s.get("shipped_at")));
        return f;
    }
}
