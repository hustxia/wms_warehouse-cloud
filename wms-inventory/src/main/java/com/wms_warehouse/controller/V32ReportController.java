package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.util.CsvExport;
import com.wms_warehouse.service.V32ReportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * V3.2 F-11/F-12：库存域报表（4 个新报表 + 同口径 CSV 导出）与四类运营看板。
 *
 * <p>导出端点与页面端点调用同一个 service 方法，仅做 CSV 序列化，不存在第二套 SQL 口径。
 */
@RestController
public class V32ReportController {

    @Autowired
    private V32ReportService reportService;

    // ---------------- F-11 报表 ----------------

    @GetMapping("/wms_inventory/reports/location-utilization")
    public Result<Map<String, Object>> locationUtilization(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.locationUtilization(warehouseId));
    }

    @GetMapping("/wms_inventory/reports/location-utilization/zone")
    public Result<Map<String, Object>> locationUtilizationByZone(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.locationUtilizationByZone(warehouseId));
    }

    @GetMapping("/wms_inventory/reports/location-utilization/export")
    public ResponseEntity<byte[]> locationUtilizationExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "dimension", required = false, defaultValue = "location") String dimension) {
        if ("zone".equalsIgnoreCase(dimension)) {
            Map<String, Object> data = reportService.locationUtilizationByZone(warehouseId);
            return CsvExport.response("库区利用率.csv",
                    List.of("库区ID", "库区编码", "库区名称", "库位数", "使用数", "满库数", "空库数",
                            "容量未配置数", "容量合计", "在库合计", "利用率"),
                    List.of("zoneId", "zoneCode", "zoneName", "locationCount", "usedCount", "fullCount", "idleCount",
                            "noCapacityCount", "capacitySum", "onHandSum", "utilizationRate"),
                    rows(data));
        }
        Map<String, Object> data = reportService.locationUtilization(warehouseId);
        return CsvExport.response("库位利用率.csv",
                List.of("库位ID", "库位编码", "仓库ID", "库区ID", "库位类型", "最大容量", "在库量", "已分配", "已锁定",
                        "可用量", "利用率", "SKU数", "批次数", "状态"),
                List.of("locationId", "locationCode", "warehouseId", "zoneId", "locationTypeLabel", "maxCapacity",
                        "onHand", "allocated", "locked", "available", "utilizationRate", "skuCount", "batchCount", "statusLabel"),
                rows(data));
    }

    @GetMapping("/wms_inventory/reports/shortage")
    public Result<Map<String, Object>> shortage(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "skuId", required = false) Long skuId) {
        return Result.ok(reportService.shortage(warehouseId, skuId));
    }

    @GetMapping("/wms_inventory/reports/shortage/export")
    public ResponseEntity<byte[]> shortageExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "skuId", required = false) Long skuId) {
        Map<String, Object> data = reportService.shortage(warehouseId, skuId);
        return CsvExport.response("缺货报表.csv",
                List.of("仓库ID", "SKU ID", "SKU编码", "SKU名称", "涉及订单数", "需求量", "可用量", "缺口量", "缺口率"),
                List.of("warehouseId", "skuId", "skuCode", "skuName", "orderCount", "demandQty", "availableQty",
                        "shortageQty", "shortageRate"),
                rows(data));
    }

    @GetMapping("/wms_inventory/reports/exception")
    public Result<Map<String, Object>> exceptionReport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to) {
        return Result.ok(reportService.exceptionReport(warehouseId, from, to));
    }

    @GetMapping("/wms_inventory/reports/exception/export")
    public ResponseEntity<byte[]> exceptionExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to) {
        Map<String, Object> data = reportService.exceptionReport(warehouseId, from, to);
        return CsvExport.response("异常报表.csv",
                List.of("异常类型", "总数", "未处理", "处理中", "已关闭", "加急未关闭", "平均关闭时长(小时)"),
                List.of("exceptionTypeLabel", "total", "openCount", "handlingCount", "closedCount", "urgentOpenCount",
                        "avgCloseHours"),
                rows(data));
    }

    @GetMapping("/wms_inventory/reports/stocktake")
    public Result<Map<String, Object>> stocktakeReport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "dimension", required = false) String dimension) {
        // V8.2：dimension 可选（REASON=附带原因分布），不传时返回结构与既有完全一致
        return Result.ok(reportService.stocktakeReport(warehouseId, from, to, dimension));
    }

    @GetMapping("/wms_inventory/reports/stocktake/export")
    public ResponseEntity<byte[]> stocktakeExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to) {
        Map<String, Object> data = reportService.stocktakeReport(warehouseId, from, to);
        return CsvExport.response("盘点报表.csv",
                List.of("盘点单ID", "盘点单号", "仓库ID", "盘点类型", "状态", "明细行数", "已录数行数", "账面数量",
                        "实盘数量", "盘盈数量", "盘亏数量", "差异数量", "确认时间"),
                List.of("stocktakeId", "stocktakeNo", "warehouseId", "stocktakeTypeLabel", "statusLabel", "itemCount",
                        "countedCount", "systemQty", "countedQty", "profitQty", "lossQty", "diffQty", "confirmedAt"),
                rows(data));
    }

    // ---------------- F-12 四类看板 ----------------

    @GetMapping("/wms_dashboard/inventory")
    public Result<Map<String, Object>> dashboardInventory(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.dashboardInventory(warehouseId));
    }

    @GetMapping("/wms_dashboard/progress")
    public Result<Map<String, Object>> dashboardProgress(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.dashboardProgress(warehouseId));
    }

    @GetMapping("/wms_dashboard/inbound")
    public Result<Map<String, Object>> dashboardInbound(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.dashboardInbound(warehouseId));
    }

    @GetMapping("/wms_dashboard/outbound")
    public Result<Map<String, Object>> dashboardOutbound(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.dashboardOutbound(warehouseId));
    }

    @GetMapping("/wms_dashboard/exception-alert")
    public Result<Map<String, Object>> dashboardExceptionAlert(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.dashboardExceptionAlert(warehouseId));
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Map<String, Object> data) {
        Object rows = data.get("rows");
        return rows instanceof List<?> list ? (List<Map<String, Object>>) list : List.of();
    }
}
