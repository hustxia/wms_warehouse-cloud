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

/** V3.3 F-03 打印取数（入库域）：收货单/上架标签用真实字段渲染。 */
@RestController
public class InternalPrintDataController {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @GetMapping("/internal/print/data")
    public Result<Map<String, Object>> data(@RequestParam("docType") String docType,
                                            @RequestParam("docId") Long docId) {
        if (!"INBOUND".equalsIgnoreCase(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "入库域不支持的单据类型：" + docType);
        }
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT order_no, order_type, status, ref_no, supplier_id, warehouse_id, owner_id, expected_date,"
                        + " created_at FROM wms_inbound_order WHERE id = ? AND deleted = 0", docId);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "入库单不存在：" + docId);
        }
        Map<String, Object> order = rows.get(0);
        Map<String, Object> totals = jdbcTemplate.queryForMap(
                "SELECT COUNT(*) AS line_count, COALESCE(SUM(expected_qty),0) AS expected_qty,"
                        + " COALESCE(SUM(received_qty),0) AS received_qty"
                        + " FROM wms_inbound_order_item WHERE order_id = ? AND deleted = 0", docId);
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("orderNo", order.get("order_no"));
        f.put("orderType", order.get("order_type"));
        f.put("status", order.get("status"));
        f.put("refNo", order.get("ref_no"));
        f.put("supplierId", order.get("supplier_id"));
        f.put("warehouseId", order.get("warehouse_id"));
        f.put("ownerId", order.get("owner_id"));
        f.put("expectedDate", String.valueOf(order.get("expected_date")));
        f.put("createdAt", String.valueOf(order.get("created_at")));
        f.put("lineCount", totals.get("line_count"));
        f.put("expectedQty", totals.get("expected_qty"));
        f.put("receivedQty", totals.get("received_qty"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("docType", "INBOUND");
        out.put("docId", String.valueOf(docId));
        out.put("fields", f);
        return Result.ok(out);
    }
}
