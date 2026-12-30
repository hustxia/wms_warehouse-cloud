package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V51ReturnService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V5.1 退货与逆向物流统一入口（路径挂在既有网关前缀 /wms_inventory/** 下）。
 * 权限点见 {@code V51ApiPerms}：rma=退货预约，receipt=退货收货/质检/上架，disposal=处置/追溯/报表。
 */
@RestController
public class V51Controller {

    @Autowired
    private V51ReturnService returnService;

    // ---------------- F-01 元数据 ----------------

    @GetMapping("/wms_inventory/v51/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(returnService.meta());
    }

    // ---------------- F-02 / F-03 退货预约 ----------------

    @PostMapping("/wms_inventory/v51/request/create")
    public Result<Map<String, Object>> requestCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.requestCreate(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/request/approve")
    public Result<Map<String, Object>> requestApprove(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.requestApprove(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/request/reject")
    public Result<Map<String, Object>> requestReject(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.requestReject(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/request/cancel")
    public Result<Map<String, Object>> requestCancel(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.requestCancel(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/request/page")
    public Result<Map<String, Object>> requestPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(returnService.requestPage(body == null ? Map.of() : body));
    }

    @GetMapping("/wms_inventory/v51/request/{id}")
    public Result<Map<String, Object>> requestDetail(@PathVariable("id") Long id) {
        return Result.ok(returnService.requestDetail(id));
    }

    // ---------------- F-04 / F-05 / F-06 退货收货、质检与上架 ----------------

    @PostMapping("/wms_inventory/v51/receipt/create")
    public Result<Map<String, Object>> receiptCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.receiptCreate(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/receipt/qc")
    public Result<Map<String, Object>> receiptQc(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.receiptQc(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/receipt/putaway")
    public Result<Map<String, Object>> receiptPutaway(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.receiptPutaway(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/receipt/page")
    public Result<Map<String, Object>> receiptPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(returnService.receiptPage(body == null ? Map.of() : body));
    }

    @GetMapping("/wms_inventory/v51/receipt/{id}")
    public Result<Map<String, Object>> receiptDetail(@PathVariable("id") Long id) {
        return Result.ok(returnService.receiptDetail(id));
    }

    // ---------------- F-07 / F-08 / F-09 处置、追溯与原因码 ----------------

    @PostMapping("/wms_inventory/v51/disposal/create")
    public Result<Map<String, Object>> disposalCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(returnService.disposalCreate(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v51/disposal/page")
    public Result<Map<String, Object>> disposalPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(returnService.disposalPage(body == null ? Map.of() : body));
    }

    @GetMapping("/wms_inventory/v51/trace")
    public Result<Map<String, Object>> trace(@RequestParam(value = "rmaNo", required = false) String rmaNo,
                                             @RequestParam(value = "sourceOrderNo", required = false) String sourceOrderNo,
                                             @RequestParam(value = "batchNo", required = false) String batchNo) {
        Map<String, Object> q = new LinkedHashMap<>();
        if (rmaNo != null) q.put("rmaNo", rmaNo);
        if (sourceOrderNo != null) q.put("sourceOrderNo", sourceOrderNo);
        if (batchNo != null) q.put("batchNo", batchNo);
        return Result.ok(returnService.trace(q));
    }

    @PostMapping("/wms_inventory/v51/report/reason")
    public Result<Map<String, Object>> reasonReport(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(returnService.reasonReport(body == null ? Map.of() : body));
    }
}
