package com.wms_warehouse.pda.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.util.CsvExport;
import com.wms_warehouse.pda.service.PdaReportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/** V3.2 F-11/F-12：PDA 报表（人员绩效/拣货效率 + CSV）与 PDA 看板。 */
@RestController
public class PdaReportController {

    @Autowired
    private PdaReportService reportService;

    @GetMapping("/pda/reports/performance")
    public Result<Map<String, Object>> performance(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.performance(warehouseId));
    }

    @GetMapping("/pda/reports/performance/export")
    public ResponseEntity<byte[]> performanceExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return CsvExport.response("人员绩效.csv",
                List.of("作业员", "任务数", "完成数", "进行中", "待抢", "完成率", "任务总量", "平均完成时长(分钟)", "异常差错数"),
                List.of("username", "taskCount", "doneCount", "doingCount", "poolCount", "completionRate",
                        "totalQty", "avgFinishMinutes", "errorCount"),
                rows(reportService.performance(warehouseId)));
    }

    @GetMapping("/pda/reports/pick-efficiency")
    public Result<Map<String, Object>> pickEfficiency(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "days", required = false) Integer days) {
        return Result.ok(reportService.pickEfficiency(warehouseId, days));
    }

    @GetMapping("/pda/reports/pick-efficiency/export")
    public ResponseEntity<byte[]> pickEfficiencyExport(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "days", required = false) Integer days) {
        return CsvExport.response("拣货效率.csv",
                List.of("日期", "任务数", "完成数", "任务量", "已拣量", "完成率", "平均拣货时长(分钟)", "每小时拣货量"),
                List.of("statDate", "taskCount", "doneCount", "taskQty", "pickedQty", "pickRate",
                        "avgPickMinutes", "qtyPerHour"),
                rows(reportService.pickEfficiency(warehouseId, days)));
    }

    @GetMapping("/pda/dashboard/tasks")
    public Result<Map<String, Object>> dashboardTasks(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(reportService.dashboardTasks(warehouseId));
    }

    @GetMapping("/pda/dashboard/exception-alert")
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
