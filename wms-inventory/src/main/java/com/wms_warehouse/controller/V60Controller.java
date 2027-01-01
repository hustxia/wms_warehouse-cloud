package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V60StrategyService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V6.0 规则引擎与策略可配置统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V60ApiPerms}：strategy / decision / billing（fail-closed）。
 */
@RestController
public class V60Controller {

    @Autowired
    private V60StrategyService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    @GetMapping("/wms_inventory/v60/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- 策略配置（列转行，切换零 DDL） ----------------

    @PostMapping("/wms_inventory/v60/strategy/page")
    public Result<Map<String, Object>> strategyPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.strategyPage(body(b)));
    }

    @PostMapping("/wms_inventory/v60/strategy/save")
    public Result<Map<String, Object>> strategySave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.strategySave(body(b)));
    }

    @PostMapping("/wms_inventory/v60/strategy/toggle")
    public Result<Map<String, Object>> strategyToggle(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.strategyToggle(body(b)));
    }

    @PostMapping("/wms_inventory/v60/strategy/switch")
    public Result<Map<String, Object>> strategySwitch(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.strategySwitch(body(b)));
    }

    @GetMapping("/wms_inventory/v60/strategy/effective")
    public Result<Map<String, Object>> strategyEffective(
            @RequestParam("strategyCode") String strategyCode,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId,
            @RequestParam(value = "carrier", required = false) String carrier) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("strategyCode", strategyCode);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        if (carrier != null) b.put("carrier", carrier);
        return Result.ok(svc.strategyEffective(b));
    }

    @PostMapping("/wms_inventory/v60/strategy/candidates")
    public Result<Map<String, Object>> strategyCandidates(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.strategyCandidates(body(b)));
    }

    @PostMapping("/wms_inventory/v60/strategy/allocate")
    public Result<Map<String, Object>> strategyAllocate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.strategyAllocate(body(b)));
    }

    // ---------------- 拣货与路径、波次与合并 ----------------

    @PostMapping("/wms_inventory/v60/pick/advise")
    public Result<Map<String, Object>> pickAdvise(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickAdvise(body(b)));
    }

    @PostMapping("/wms_inventory/v60/pick/path/override")
    public Result<Map<String, Object>> pickPathOverride(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickPathOverride(body(b)));
    }

    @PostMapping("/wms_inventory/v60/wave/plan")
    public Result<Map<String, Object>> wavePlan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.wavePlan(body(b)));
    }

    @PostMapping("/wms_inventory/v60/order/merge/plan")
    public Result<Map<String, Object>> orderMergePlan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.orderMergePlan(body(b)));
    }

    // ---------------- 订单拆分、承运商、库位、补货、优先级 ----------------

    @PostMapping("/wms_inventory/v60/order/split")
    public Result<Map<String, Object>> orderSplit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.orderSplit(body(b)));
    }

    @PostMapping("/wms_inventory/v60/order/split/page")
    public Result<Map<String, Object>> orderSplitPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.orderSplitPage(body(b)));
    }

    @PostMapping("/wms_inventory/v60/carrier/select")
    public Result<Map<String, Object>> carrierSelect(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.carrierSelect(body(b)));
    }

    @PostMapping("/wms_inventory/v60/location/assign")
    public Result<Map<String, Object>> locationAssign(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.locationAssign(body(b)));
    }

    @PostMapping("/wms_inventory/v60/replenish/plan")
    public Result<Map<String, Object>> replenishPlan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.replenishPlan(body(b)));
    }

    @PostMapping("/wms_inventory/v60/priority/plan")
    public Result<Map<String, Object>> priorityPlan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.priorityPlan(body(b)));
    }

    // ---------------- 决策留痕（只追加） ----------------

    @PostMapping("/wms_inventory/v60/decision/page")
    public Result<Map<String, Object>> decisionPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.decisionPage(body(b)));
    }

    @GetMapping("/wms_inventory/v60/decision/detail")
    public Result<Map<String, Object>> decisionDetail(@RequestParam("id") String id) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        return Result.ok(svc.decisionDetail(b));
    }

    // ---------------- 阶梯计费 ----------------

    @PostMapping("/wms_inventory/v60/billing/tier/page")
    public Result<Map<String, Object>> billingTierPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.billingTierPage(body(b)));
    }

    @PostMapping("/wms_inventory/v60/billing/tier/save")
    public Result<Map<String, Object>> billingTierSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.billingTierSave(body(b)));
    }

    @PostMapping("/wms_inventory/v60/billing/tier/calc")
    public Result<Map<String, Object>> billingTierCalc(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.billingTierCalc(body(b)));
    }
}
