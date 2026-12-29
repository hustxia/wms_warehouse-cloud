package com.wms_warehouse.pda.controller;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.entity.WmsPrinter;
import com.wms_warehouse.service.PrintJobService;
import com.wms_warehouse.service.WmsPrinterService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * V3.3 F-03：打印机档案与打印任务（服务端渲染 + 留痕 + CSV 导出）。
 */
@RestController
public class V33PrintController {

    @Autowired
    private WmsPrinterService printerService;

    @Autowired
    private PrintJobService jobService;

    // ---------------- 打印机档案 ----------------

    @PostMapping("/wms_printer/page")
    public Result<Map<String, Object>> printerPage(@RequestBody Map<String, Object> body) {
        Object status = body.get("status");
        return Result.ok(printerService.page(
                num(body.get("pageNum")), size(body.get("pageSize")),
                body.get("keyword") == null ? null : String.valueOf(body.get("keyword")),
                status == null || "".equals(status) ? null : Integer.valueOf(String.valueOf(status)),
                body.get("warehouseId") == null ? null : Long.valueOf(String.valueOf(body.get("warehouseId")))));
    }

    @GetMapping("/wms_printer/options")
    public Result<List<WmsPrinter>> printerOptions(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        return Result.ok(printerService.options(warehouseId));
    }

    @GetMapping("/wms_printer/{id}")
    public Result<WmsPrinter> printerDetail(@PathVariable("id") Long id) {
        return Result.ok(printerService.detail(id));
    }

    @PostMapping("/wms_printer")
    public Result<Map<String, Object>> printerAdd(@RequestBody WmsPrinter printer) {
        return Result.ok(printerService.add(printer));
    }

    @PutMapping("/wms_printer")
    public Result<Map<String, Object>> printerUpdate(@RequestBody WmsPrinter printer) {
        return Result.ok(printerService.update(printer));
    }

    @DeleteMapping("/wms_printer/{id}")
    public Result<Map<String, Object>> printerDelete(@PathVariable("id") Long id) {
        return Result.ok(printerService.remove(id));
    }

    @PostMapping("/wms_printer/{id}/default")
    public Result<Map<String, Object>> printerDefault(@PathVariable("id") Long id) {
        return Result.ok(printerService.setDefault(id));
    }

    // ---------------- 打印任务 ----------------

    @PostMapping("/wms_print_job/render")
    public Result<Map<String, Object>> render(@RequestBody Map<String, Object> body) {
        return Result.ok(jobService.render(body));
    }

    @PostMapping("/wms_print_job/page")
    public Result<Map<String, Object>> jobPage(@RequestBody Map<String, Object> body) {
        return Result.ok(jobService.page(
                num(body.get("pageNum")), size(body.get("pageSize")),
                body.get("docType") == null ? null : String.valueOf(body.get("docType")),
                body.get("status") == null ? null : String.valueOf(body.get("status")),
                body.get("printerCode") == null ? null : String.valueOf(body.get("printerCode")),
                body.get("docNo") == null ? null : String.valueOf(body.get("docNo"))));
    }

    @GetMapping("/wms_print_job/{id}")
    public Result<?> jobDetail(@PathVariable("id") Long id) {
        return Result.ok(jobService.detail(id));
    }

    @GetMapping("/wms_print_job/export")
    public ResponseEntity<byte[]> jobExport(
            @RequestParam(value = "docType", required = false) String docType,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "printerCode", required = false) String printerCode,
            @RequestParam(value = "docNo", required = false) String docNo) {
        return jobService.export(docType, status, printerCode, docNo);
    }

    @PostMapping("/wms_print_job/{id}/printed")
    public Result<Map<String, Object>> printed(@PathVariable("id") Long id) {
        return Result.ok(jobService.printed(id, operator()));
    }

    @PostMapping("/wms_print_job/{id}/failed")
    public Result<Map<String, Object>> failed(@PathVariable("id") Long id,
                                              @RequestBody(required = false) Map<String, Object> body) {
        String reason = body == null || body.get("reason") == null ? null : String.valueOf(body.get("reason"));
        return Result.ok(jobService.failed(id, reason));
    }

    private static String operator() {
        String name = UserContext.getUsername();
        return name == null || name.isEmpty() ? "system" : name;
    }

    private static Integer num(Object o) {
        return o == null || "".equals(o) ? 1 : Integer.valueOf(String.valueOf(o));
    }

    private static Integer size(Object o) {
        return o == null || "".equals(o) ? 20 : Integer.valueOf(String.valueOf(o));
    }
}
