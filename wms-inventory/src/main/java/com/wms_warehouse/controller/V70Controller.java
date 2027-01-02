package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V70AnalyticsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V7.0 经营分析与开放平台治理统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V70ApiPerms}：analytics / subscription / openapi（fail-closed）。
 * 全部只读统计 + 幂等配置动作，不写库存数量。
 */
@RestController
public class V70Controller {

    @Autowired
    private V70AnalyticsService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-01 / F-02 元数据与指标字典 ----------------

    @GetMapping("/wms_inventory/v70/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    @PostMapping("/wms_inventory/v70/metric/dict")
    public Result<Map<String, Object>> metricDict(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.metricDict(body(b)));
    }

    // ---------------- F-03 / F-04 指标快照与经营看板 ----------------

    @PostMapping("/wms_inventory/v70/snapshot/generate")
    public Result<Map<String, Object>> snapshotGenerate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.snapshotGenerate(body(b)));
    }

    @PostMapping("/wms_inventory/v70/snapshot/page")
    public Result<Map<String, Object>> snapshotPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.snapshotPage(body(b)));
    }

    @PostMapping("/wms_inventory/v70/dashboard")
    public Result<Map<String, Object>> dashboard(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.dashboard(body(b)));
    }

    // ---------------- F-05 / F-10 报表订阅与导出任务 ----------------

    @PostMapping("/wms_inventory/v70/subscription/page")
    public Result<Map<String, Object>> subscriptionPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.subscriptionPage(body(b)));
    }

    @PostMapping("/wms_inventory/v70/subscription/save")
    public Result<Map<String, Object>> subscriptionSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.subscriptionSave(body(b)));
    }

    @PostMapping("/wms_inventory/v70/subscription/run")
    public Result<Map<String, Object>> subscriptionRun(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.subscriptionRun(body(b)));
    }

    @PostMapping("/wms_inventory/v70/subscription/toggle")
    public Result<Map<String, Object>> subscriptionToggle(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.subscriptionToggle(body(b)));
    }

    // ---------------- F-06 密钥轮换（只追加历史，掩码展示） ----------------

    @PostMapping("/wms_inventory/v70/open/key/rotate")
    public Result<Map<String, Object>> openKeyRotate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openKeyRotate(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/key/history")
    public Result<Map<String, Object>> openKeyHistory(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openKeyHistory(body(b)));
    }

    // ---------------- F-07 限流策略（列转行，热更新零 DDL） ----------------

    @PostMapping("/wms_inventory/v70/open/rate/page")
    public Result<Map<String, Object>> openRatePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openRatePage(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/rate/save")
    public Result<Map<String, Object>> openRateSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openRateSave(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/rate/toggle")
    public Result<Map<String, Object>> openRateToggle(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openRateToggle(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/rate/effective")
    public Result<Map<String, Object>> openRateEffective(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openRateEffective(body(b)));
    }

    // ---------------- F-08 / F-09 SLA 与应用健康分 ----------------

    @PostMapping("/wms_inventory/v70/open/sla/page")
    public Result<Map<String, Object>> openSlaPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openSlaPage(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/sla/calc")
    public Result<Map<String, Object>> openSlaCalc(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openSlaCalc(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/app/health")
    public Result<Map<String, Object>> openAppHealth(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openAppHealth(body(b)));
    }

    @PostMapping("/wms_inventory/v70/open/app/toggle")
    public Result<Map<String, Object>> openAppToggle(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.openAppToggle(body(b)));
    }

    // ---------------- F-11 / F-12 只读导出与守卫核验 ----------------

    @GetMapping("/wms_inventory/v70/export/csv")
    public Result<Map<String, Object>> exportCsv(
            @RequestParam("type") String type,
            @RequestParam(value = "statDate", required = false) String statDate,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId,
            @RequestParam(value = "appId", required = false) String appId,
            @RequestParam(value = "reportCode", required = false) String reportCode) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("type", type);
        if (statDate != null) b.put("statDate", statDate);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        if (appId != null) b.put("appId", appId);
        if (reportCode != null) b.put("reportCode", reportCode);
        return Result.ok(svc.exportCsv(b));
    }

    @PostMapping("/wms_inventory/v70/guard/verify")
    public Result<Map<String, Object>> guardVerify(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.guardVerify(body(b)));
    }
}
