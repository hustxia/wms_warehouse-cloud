package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V71HealthService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V7.1 库存健康度与补货建议统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V71ApiPerms}：health / replenish / board（fail-closed）。
 *
 * <p>F-01 健康度评分（只读计算）、F-02 快照按日幂等重算与趋势、F-03 补货建议幂等生成、
 * F-04 建议确认/驳回闭环（只生成 wms_replenish_task，不执行补货、不改库存数量）、F-05 只读看板与 CSV 导出。
 * 四个写端点（snapshot/recalc、advice/generate、advice/confirm、advice/reject）均 requestId 幂等。
 */
@RestController
public class V71Controller {

    @Autowired
    private V71HealthService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-00 元数据与口径 ----------------

    @GetMapping("/wms_inventory/v71/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-01 库存健康度评分（只读，不落库） ----------------

    @PostMapping("/wms_inventory/v71/health/calc")
    public Result<Map<String, Object>> healthCalc(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.healthCalc(body(b)));
    }

    // ---------------- F-02 健康度快照（按日幂等重算）与趋势 ----------------

    @PostMapping("/wms_inventory/v71/health/snapshot/recalc")
    public Result<Map<String, Object>> healthSnapshotRecalc(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.healthSnapshotRecalc(body(b)));
    }

    @PostMapping("/wms_inventory/v71/health/snapshot/page")
    public Result<Map<String, Object>> healthSnapshotPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.healthSnapshotPage(body(b)));
    }

    @PostMapping("/wms_inventory/v71/health/trend")
    public Result<Map<String, Object>> healthTrend(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.healthTrend(body(b)));
    }

    // ---------------- F-03 补货建议（安全库存缺口，幂等生成） ----------------

    @PostMapping("/wms_inventory/v71/advice/generate")
    public Result<Map<String, Object>> adviceGenerate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.adviceGenerate(body(b)));
    }

    @PostMapping("/wms_inventory/v71/advice/page")
    public Result<Map<String, Object>> advicePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.advicePage(body(b)));
    }

    // ---------------- F-04 建议确认闭环（只生成补货任务） ----------------

    @PostMapping("/wms_inventory/v71/advice/confirm")
    public Result<Map<String, Object>> adviceConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.adviceConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v71/advice/reject")
    public Result<Map<String, Object>> adviceReject(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.adviceReject(body(b)));
    }

    // ---------------- F-05 只读看板与 CSV 导出 ----------------

    @PostMapping("/wms_inventory/v71/board/dashboard")
    public Result<Map<String, Object>> boardDashboard(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.boardDashboard(body(b)));
    }

    @PostMapping("/wms_inventory/v71/export/csv")
    public Result<Map<String, Object>> exportCsv(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.exportCsv(body(b)));
    }
}
