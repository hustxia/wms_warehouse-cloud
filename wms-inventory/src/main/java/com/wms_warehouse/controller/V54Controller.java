package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V54OpsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.4 增值服务与组合加工统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V54ApiPerms}：vas / crossdock / consignment。
 */
@RestController
public class V54Controller {

    @Autowired
    private V54OpsService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? Map.of() : b;
    }

    @GetMapping("/wms_inventory/v54/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-01 ~ F-04 增值工单与组套拆套 ----------------

    @PostMapping("/wms_inventory/v54/vas/create")
    public Result<Map<String, Object>> vasCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.vasCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v54/vas/start")
    public Result<Map<String, Object>> vasStart(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.vasStart(body(b)));
    }

    @PostMapping("/wms_inventory/v54/vas/finish")
    public Result<Map<String, Object>> vasFinish(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.vasFinish(body(b)));
    }

    @PostMapping("/wms_inventory/v54/vas/cancel")
    public Result<Map<String, Object>> vasCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.vasCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v54/vas/page")
    public Result<Map<String, Object>> vasPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.vasPage(body(b)));
    }

    @GetMapping("/wms_inventory/v54/vas/detail")
    public Result<Map<String, Object>> vasDetail(@RequestParam("orderNo") String orderNo) {
        return Result.ok(svc.vasDetail(orderNo));
    }

    @PostMapping("/wms_inventory/v54/vas/charge/page")
    public Result<Map<String, Object>> vasChargePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.vasChargePage(body(b)));
    }

    // ---------------- F-07 ~ F-10 越库与直通 ----------------

    @PostMapping("/wms_inventory/v54/crossdock/create")
    public Result<Map<String, Object>> crossdockCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.crossdockCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v54/crossdock/confirm")
    public Result<Map<String, Object>> crossdockConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.crossdockConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v54/crossdock/cancel")
    public Result<Map<String, Object>> crossdockCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.crossdockCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v54/crossdock/page")
    public Result<Map<String, Object>> crossdockPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.crossdockPage(body(b)));
    }

    // ---------------- F-05 / F-06 寄售 / VMI ----------------

    @PostMapping("/wms_inventory/v54/consignment/in")
    public Result<Map<String, Object>> consignmentIn(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.consignmentIn(body(b)));
    }

    @PostMapping("/wms_inventory/v54/consignment/out")
    public Result<Map<String, Object>> consignmentOut(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.consignmentOut(body(b)));
    }

    @PostMapping("/wms_inventory/v54/consignment/page")
    public Result<Map<String, Object>> consignmentPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.consignmentPage(body(b)));
    }

    @PostMapping("/wms_inventory/v54/consignment/stock")
    public Result<Map<String, Object>> consignmentStock(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.consignmentStock(body(b)));
    }

    // ---------------- F-11 ~ F-13 生产与 MES ----------------

    @PostMapping("/wms_inventory/v54/produce/receipt")
    public Result<Map<String, Object>> produceReceipt(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.produceReceipt(body(b)));
    }

    @PostMapping("/wms_inventory/v54/produce/issue")
    public Result<Map<String, Object>> produceIssue(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.produceIssue(body(b)));
    }

    @PostMapping("/wms_inventory/v54/produce/page")
    public Result<Map<String, Object>> producePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.producePage(body(b)));
    }

    @PostMapping("/wms_inventory/v54/mes/material")
    public Result<Map<String, Object>> mesMaterial(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.mesMaterial(body(b)));
    }

    @PostMapping("/wms_inventory/v54/mes/log/page")
    public Result<Map<String, Object>> mesLogPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.mesLogPage(body(b)));
    }
}
