package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V61ReconcileService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V6.1 一致性对账与差异工单闭环统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V61ApiPerms}：run / diff / adjust（fail-closed，20 个端点）。
 */
@RestController
public class V61Controller {

    @Autowired
    private V61ReconcileService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-01 元数据 ----------------
    @GetMapping("/wms_inventory/v61/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-02 在库快照采集与查询 ----------------
    @PostMapping("/wms_inventory/v61/snapshot/capture")
    public Result<Map<String, Object>> snapshotCapture(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.snapshotCapture(body(b)));
    }

    @PostMapping("/wms_inventory/v61/snapshot/page")
    public Result<Map<String, Object>> snapshotPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.snapshotPage(body(b)));
    }

    // ---------------- F-03 对账任务与差异扫描 ----------------
    @PostMapping("/wms_inventory/v61/run/scan")
    public Result<Map<String, Object>> runScan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.runScan(body(b)));
    }

    @PostMapping("/wms_inventory/v61/run/page")
    public Result<Map<String, Object>> runPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.runPage(body(b)));
    }

    @GetMapping("/wms_inventory/v61/run/detail")
    public Result<Map<String, Object>> runDetail(@RequestParam("id") String id) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        return Result.ok(svc.runDetail(b));
    }

    // ---------------- F-04 / F-05 差异工单状态机与原因证据 ----------------
    @PostMapping("/wms_inventory/v61/diff/page")
    public Result<Map<String, Object>> diffPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffPage(body(b)));
    }

    @GetMapping("/wms_inventory/v61/diff/detail")
    public Result<Map<String, Object>> diffDetail(@RequestParam("id") String id) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        return Result.ok(svc.diffDetail(b));
    }

    @PostMapping("/wms_inventory/v61/diff/transition")
    public Result<Map<String, Object>> diffTransition(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffTransition(body(b)));
    }

    @PostMapping("/wms_inventory/v61/diff/reason")
    public Result<Map<String, Object>> diffReason(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffReason(body(b)));
    }

    // ---------------- F-08 双人制复核（只追加） ----------------
    @PostMapping("/wms_inventory/v61/review/submit")
    public Result<Map<String, Object>> reviewSubmit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.reviewSubmit(body(b)));
    }

    @PostMapping("/wms_inventory/v61/review/confirm")
    public Result<Map<String, Object>> reviewConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.reviewConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v61/review/page")
    public Result<Map<String, Object>> reviewPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.reviewPage(body(b)));
    }

    // ---------------- F-06 / F-07 冲销调整（唯一入口 InventoryCoreService） ----------------
    @PostMapping("/wms_inventory/v61/adjust/execute")
    public Result<Map<String, Object>> adjustExecute(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.adjustExecute(body(b)));
    }

    @PostMapping("/wms_inventory/v61/adjust/page")
    public Result<Map<String, Object>> adjustPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.adjustPage(body(b)));
    }

    @GetMapping("/wms_inventory/v61/adjust/detail")
    public Result<Map<String, Object>> adjustDetail(@RequestParam("id") String id) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        return Result.ok(svc.adjustDetail(b));
    }

    // ---------------- F-12 清理复核与闭环 ----------------
    @PostMapping("/wms_inventory/v61/diff/close")
    public Result<Map<String, Object>> diffClose(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffClose(body(b)));
    }

    // ---------------- F-09 差异趋势与汇总 ----------------
    @PostMapping("/wms_inventory/v61/stats/trend")
    public Result<Map<String, Object>> statsTrend(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.statsTrend(body(b)));
    }

    @PostMapping("/wms_inventory/v61/stats/summary")
    public Result<Map<String, Object>> statsSummary(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.statsSummary(body(b)));
    }

    // ---------------- F-10 只读 CSV 导出 ----------------
    @PostMapping("/wms_inventory/v61/export/diff-csv")
    public Result<Map<String, Object>> exportDiffCsv(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.exportDiffCsv(body(b)));
    }
}
