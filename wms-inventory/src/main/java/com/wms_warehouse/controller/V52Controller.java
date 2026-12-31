package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V52QcService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.2 质检深化统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V52ApiPerms}：全部 /wms_inventory/v52/** 映射到 wms:v5:qc（fail-closed）。
 */
@RestController
public class V52Controller {

    @Autowired
    private V52QcService qcService;

    // ---------------- 元数据 ----------------

    @GetMapping("/wms_inventory/v52/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(qcService.meta());
    }

    // ---------------- 质检单 ----------------

    @PostMapping("/wms_inventory/v52/qc/create")
    public Result<Map<String, Object>> create(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.create(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/sample")
    public Result<Map<String, Object>> sample(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.sample(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/judge")
    public Result<Map<String, Object>> judge(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.judge(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/close")
    public Result<Map<String, Object>> close(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.close(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/outbound-release")
    public Result<Map<String, Object>> outboundRelease(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.outboundRelease(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/concession/apply")
    public Result<Map<String, Object>> concessionApply(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.concessionApply(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/concession/approve")
    public Result<Map<String, Object>> concessionApprove(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.concessionApprove(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/qc/page")
    public Result<Map<String, Object>> page(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.page(body == null ? Map.of() : body));
    }

    @GetMapping("/wms_inventory/v52/qc/report")
    public Result<Map<String, Object>> report(@RequestParam("qcNo") String qcNo) {
        return Result.ok(qcService.report(qcNo));
    }

    @GetMapping("/wms_inventory/v52/qc/trace")
    public Result<Map<String, Object>> trace(@RequestParam(value = "qcNo", required = false) String qcNo,
                                             @RequestParam(value = "batchNo", required = false) String batchNo) {
        return Result.ok(qcService.trace(qcNo, batchNo));
    }

    @GetMapping("/wms_inventory/v52/qc/{id}")
    public Result<Map<String, Object>> detail(@PathVariable("id") Long id) {
        return Result.ok(qcService.detail(id));
    }

    // ---------------- 抽样规则 ----------------

    @PostMapping("/wms_inventory/v52/sampling-rule/page")
    public Result<Map<String, Object>> rulePage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.rulePage(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/sampling-rule/save")
    public Result<Map<String, Object>> ruleSave(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.ruleSave(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/sampling-rule/delete")
    public Result<Map<String, Object>> ruleDelete(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.ruleDelete(body == null ? Map.of() : body));
    }

    // ---------------- 检验项目 ----------------

    @PostMapping("/wms_inventory/v52/inspect-item/page")
    public Result<Map<String, Object>> itemPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.itemPage(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/inspect-item/save")
    public Result<Map<String, Object>> itemSave(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.itemSave(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/inspect-item/delete")
    public Result<Map<String, Object>> itemDelete(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.itemDelete(body == null ? Map.of() : body));
    }

    // ---------------- 免检规则 ----------------

    @PostMapping("/wms_inventory/v52/exemption/page")
    public Result<Map<String, Object>> exemptionPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.exemptionPage(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/exemption/save")
    public Result<Map<String, Object>> exemptionSave(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.exemptionSave(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v52/exemption/delete")
    public Result<Map<String, Object>> exemptionDelete(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(qcService.exemptionDelete(body == null ? Map.of() : body));
    }
}
