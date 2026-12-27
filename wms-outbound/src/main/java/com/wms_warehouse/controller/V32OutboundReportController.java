package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.util.CsvExport;
import com.wms_warehouse.service.V32OutboundReportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** V3.2 F-11：出库履约概览报表与同口径 CSV 导出。 */
@RestController
public class V32OutboundReportController {

    @Autowired
    private V32OutboundReportService reportService;

    @GetMapping("/wms_outbound_order/reports/fulfillment")
    public Result<Map<String, Object>> fulfillment(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.fulfillment(warehouseId));
    }

    @GetMapping("/wms_outbound_order/reports/fulfillment/export")
    public ResponseEntity<byte[]> fulfillmentExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        Map<String, Object> data = reportService.fulfillment(warehouseId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = data.get("rows") instanceof List<?> list
                ? (List<Map<String, Object>>) list : List.of();
        return CsvExport.response("履约概览.csv",
                List.of("订单状态", "订单数", "订单数量", "已拣数量", "已发数量"),
                List.of("status", "orderCount", "orderQty", "pickedQty", "shippedQty"),
                rows);
    }
}
