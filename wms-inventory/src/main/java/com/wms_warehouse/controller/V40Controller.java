package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V40AdviceService;
import com.wms_warehouse.service.V40BillingService;
import com.wms_warehouse.service.V40DashboardService;
import com.wms_warehouse.service.V40OutboxService;
import com.wms_warehouse.service.V40QcService;
import com.wms_warehouse.service.V40TraceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** V4.0 规模化与协同智能统一入口（路径挂在既有网关前缀下，无需改路由表）。 */
@RestController
public class V40Controller {

    @Autowired private V40OutboxService outboxService;
    @Autowired private V40TraceService traceService;
    @Autowired private V40BillingService billingService;
    @Autowired private V40AdviceService adviceService;
    @Autowired private V40DashboardService dashboardService;
    @Autowired private V40QcService qcService;

    // ---------------- F-01 / F-08 / F-10 ----------------

    @PostMapping("/wms_inventory/v4/owner-scope/page")
    public Result<Map<String, Object>> ownerScopePage(@RequestBody Map<String, Object> body) {
        return Result.ok(dashboardService.ownerScopePage(body));
    }

    @GetMapping("/wms_inventory/v4/dashboard/owner")
    public Result<Map<String, Object>> ownerDashboard(
            @RequestParam(value = "ownerId", required = false) Long ownerId,
            @RequestParam(value = "warehouseId", required = false) Long warehouseId,
            @RequestParam(value = "skuId", required = false) Long skuId) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (ownerId != null) body.put("ownerId", ownerId);
        if (warehouseId != null) body.put("warehouseId", warehouseId);
        if (skuId != null) body.put("skuId", skuId);
        return Result.ok(dashboardService.ownerDashboard(body));
    }

    @PostMapping("/wms_inventory/v4/audit/page")
    public Result<Map<String, Object>> auditPage(@RequestBody Map<String, Object> body) {
        return Result.ok(dashboardService.auditPage(body));
    }

    // ---------------- F-02 outbox 与死信 ----------------

    @PostMapping("/wms_inventory/v4/outbox/enqueue")
    public Result<Map<String, Object>> outboxEnqueue(@RequestBody Map<String, Object> body) {
        return Result.ok(outboxService.enqueue(body));
    }

    @PostMapping("/wms_inventory/v4/outbox/page")
    public Result<Map<String, Object>> outboxPage(@RequestBody Map<String, Object> body) {
        return Result.ok(outboxService.page(body));
    }

    @PostMapping("/wms_inventory/v4/outbox/compensate")
    public Result<Map<String, Object>> outboxCompensate(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(outboxService.compensate(body == null ? Map.of() : body));
    }

    /** 内网定时补偿入口（签名鉴权，网关不路由；不受开放 API 限流影响） */
    @PostMapping("/internal/v4/outbox/compensate")
    public Result<Map<String, Object>> internalOutboxCompensate(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(outboxService.compensate(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v4/dead-letter/page")
    public Result<Map<String, Object>> deadLetterPage(@RequestBody Map<String, Object> body) {
        return Result.ok(outboxService.deadLetterPage(body));
    }

    @PostMapping("/wms_inventory/v4/dead-letter/{id}/replay")
    public Result<Map<String, Object>> replayDeadLetter(@PathVariable("id") Long id) {
        return Result.ok(outboxService.replayDeadLetter(id));
    }

    // ---------------- F-04 追溯与 SN ----------------

    @PostMapping("/wms_inventory/v4/trace/forward")
    public Result<Map<String, Object>> traceForward(@RequestBody Map<String, Object> body) {
        return Result.ok(traceService.forward(body));
    }

    @PostMapping("/wms_inventory/v4/trace/backward")
    public Result<Map<String, Object>> traceBackward(@RequestBody Map<String, Object> body) {
        return Result.ok(traceService.backward(body));
    }

    @GetMapping("/wms_inventory/v4/trace/recall-export")
    public ResponseEntity<byte[]> recallExport(
            @RequestParam(value = "ownerId", required = false) Long ownerId,
            @RequestParam("batchNo") String batchNo,
            @RequestParam(value = "skuId", required = false) Long skuId) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (ownerId != null) body.put("ownerId", ownerId);
        body.put("batchNo", batchNo);
        if (skuId != null) body.put("skuId", skuId);
        return traceService.recallExport(body);
    }

    @PostMapping("/wms_inventory/v4/sn/register")
    public Result<Map<String, Object>> snRegister(@RequestBody Map<String, Object> body) {
        return Result.ok(traceService.registerSn(body));
    }

    @PostMapping("/wms_inventory/v4/sn/page")
    public Result<Map<String, Object>> snPage(@RequestBody Map<String, Object> body) {
        return Result.ok(traceService.snPage(body));
    }

    @GetMapping("/wms_inventory/v4/sn/{snCode}")
    public Result<Map<String, Object>> snDetail(@PathVariable("snCode") String snCode) {
        return Result.ok(traceService.snDetail(snCode));
    }

    // ---------------- F-05 计费账单 ----------------

    @PostMapping("/wms_inventory/v4/billing/generate")
    public Result<Map<String, Object>> billingGenerate(@RequestBody Map<String, Object> body) {
        return Result.ok(billingService.generate(body));
    }

    @PostMapping("/wms_inventory/v4/billing/page")
    public Result<Map<String, Object>> billingPage(@RequestBody Map<String, Object> body) {
        return Result.ok(billingService.page(body));
    }

    @PostMapping("/wms_inventory/v4/billing/{id}/confirm")
    public Result<Map<String, Object>> billingConfirm(@PathVariable("id") Long id) {
        return Result.ok(billingService.confirm(id));
    }

    @PostMapping("/wms_inventory/v4/billing/{id}/void")
    public Result<Map<String, Object>> billingVoid(@PathVariable("id") Long id) {
        return Result.ok(billingService.voidBill(id));
    }

    @GetMapping("/wms_inventory/v4/billing/{id}/export")
    public ResponseEntity<byte[]> billingExport(@PathVariable("id") Long id) {
        return billingService.export(id);
    }

    // ---------------- F-06 建议 ----------------

    @PostMapping("/wms_inventory/v4/advice/generate")
    public Result<Map<String, Object>> adviceGenerate(@RequestBody Map<String, Object> body) {
        return Result.ok(adviceService.generate(body));
    }

    @PostMapping("/wms_inventory/v4/advice/page")
    public Result<Map<String, Object>> advicePage(@RequestBody Map<String, Object> body) {
        return Result.ok(adviceService.page(body));
    }

    @PostMapping("/wms_inventory/v4/advice/{id}/confirm")
    public Result<Map<String, Object>> adviceConfirm(@PathVariable("id") Long id,
                                                      @RequestBody Map<String, Object> body) {
        return Result.ok(adviceService.confirm(id, body));
    }

    // ---------------- F-09 质检与冻结 ----------------

    @PostMapping("/wms_inventory/v4/qc/hold")
    public Result<Map<String, Object>> qcHold(@RequestBody Map<String, Object> body) {
        return Result.ok(qcService.hold(body));
    }

    @PostMapping("/wms_inventory/v4/qc/approve/{id}")
    public Result<Map<String, Object>> qcApprove(@PathVariable("id") Long id,
                                                  @RequestBody Map<String, Object> body) {
        return Result.ok(qcService.approve(id, body));
    }

    @PostMapping("/wms_inventory/v4/qc/expiry-lock")
    public Result<Map<String, Object>> qcExpiryLock(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.lockExpiring(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v4/qc/page")
    public Result<Map<String, Object>> qcPage(@RequestBody Map<String, Object> body) {
        return Result.ok(qcService.page(body));
    }
}
