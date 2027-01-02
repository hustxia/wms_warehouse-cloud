package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V62ObservabilityService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V6.2 可观测性与运维韧性统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V62ApiPerms}：trace / dlq / alert（fail-closed，对应 sys_menu 621101~621103）。
 * 全端点只读查询或幂等运维动作，绝不写库存数量。
 */
@RestController
public class V62Controller {

    @Autowired
    private V62ObservabilityService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-01 元数据 ----------------

    @GetMapping("/wms_inventory/v62/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-02 链路 span 与链路树 ----------------

    @PostMapping("/wms_inventory/v62/trace/span/save")
    public Result<Map<String, Object>> traceSpanSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.traceSpanSave(body(b)));
    }

    @PostMapping("/wms_inventory/v62/trace/span/page")
    public Result<Map<String, Object>> traceSpanPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.traceSpanPage(body(b)));
    }

    @GetMapping("/wms_inventory/v62/trace/tree")
    public Result<Map<String, Object>> traceTree(
            @RequestParam("traceId") String traceId,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("traceId", traceId);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        return Result.ok(svc.traceTree(b));
    }

    @GetMapping("/wms_inventory/v62/trace/span/detail")
    public Result<Map<String, Object>> traceSpanDetail(
            @RequestParam("id") String id,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        return Result.ok(svc.traceSpanDetail(b));
    }

    // ---------------- F-03 慢 SQL 阈值、登记、检索与 TopN ----------------

    @GetMapping("/wms_inventory/v62/slow-sql/threshold")
    public Result<Map<String, Object>> slowSqlThreshold(
            @RequestParam(value = "service", required = false) String service,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId) {
        Map<String, Object> b = new LinkedHashMap<>();
        if (service != null) b.put("service", service);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        return Result.ok(svc.slowSqlThreshold(b));
    }

    @PostMapping("/wms_inventory/v62/slow-sql/threshold/save")
    public Result<Map<String, Object>> slowSqlThresholdSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.slowSqlThresholdSave(body(b)));
    }

    @PostMapping("/wms_inventory/v62/slow-sql/record")
    public Result<Map<String, Object>> slowSqlRecord(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.slowSqlRecord(body(b)));
    }

    @PostMapping("/wms_inventory/v62/slow-sql/page")
    public Result<Map<String, Object>> slowSqlPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.slowSqlPage(body(b)));
    }

    @PostMapping("/wms_inventory/v62/slow-sql/top")
    public Result<Map<String, Object>> slowSqlTop(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.slowSqlTop(body(b)));
    }

    // ---------------- F-04 死信台账与幂等重放 ----------------

    @PostMapping("/wms_inventory/v62/dlq/page")
    public Result<Map<String, Object>> dlqPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.dlqPage(body(b)));
    }

    @PostMapping("/wms_inventory/v62/dlq/replay")
    public Result<Map<String, Object>> dlqReplay(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.dlqReplay(body(b)));
    }

    @PostMapping("/wms_inventory/v62/dlq/replay/page")
    public Result<Map<String, Object>> dlqReplayPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.dlqReplayPage(body(b)));
    }

    @GetMapping("/wms_inventory/v62/dlq/replay/detail")
    public Result<Map<String, Object>> dlqReplayDetail(
            @RequestParam("id") String id,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        return Result.ok(svc.dlqReplayDetail(b));
    }

    // ---------------- F-05 告警静默窗口 ----------------

    @PostMapping("/wms_inventory/v62/silence/create")
    public Result<Map<String, Object>> silenceCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.silenceCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v62/silence/revoke")
    public Result<Map<String, Object>> silenceRevoke(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.silenceRevoke(body(b)));
    }

    @PostMapping("/wms_inventory/v62/silence/page")
    public Result<Map<String, Object>> silencePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.silencePage(body(b)));
    }

    @PostMapping("/wms_inventory/v62/silence/effective")
    public Result<Map<String, Object>> silenceEffective(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.silenceEffective(body(b)));
    }

    // ---------------- F-06 告警状态机 ----------------

    @PostMapping("/wms_inventory/v62/alert/page")
    public Result<Map<String, Object>> alertPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.alertPage(body(b)));
    }

    @GetMapping("/wms_inventory/v62/alert/detail")
    public Result<Map<String, Object>> alertDetail(
            @RequestParam("id") String id,
            @RequestParam(value = "warehouseId", required = false) String warehouseId,
            @RequestParam(value = "ownerId", required = false) String ownerId) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        if (warehouseId != null) b.put("warehouseId", warehouseId);
        if (ownerId != null) b.put("ownerId", ownerId);
        return Result.ok(svc.alertDetail(b));
    }

    @PostMapping("/wms_inventory/v62/alert/action")
    public Result<Map<String, Object>> alertAction(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.alertAction(body(b)));
    }

    // ---------------- F-07 健康快照 ----------------

    @PostMapping("/wms_inventory/v62/health/snapshot")
    public Result<Map<String, Object>> healthSnapshot(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.healthSnapshot(body(b)));
    }

    // ---------------- F-08 运维处置工单与只追加留痕 ----------------

    @PostMapping("/wms_inventory/v62/ticket/create")
    public Result<Map<String, Object>> ticketCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.ticketCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v62/ticket/page")
    public Result<Map<String, Object>> ticketPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.ticketPage(body(b)));
    }

    @PostMapping("/wms_inventory/v62/ticket/log")
    public Result<Map<String, Object>> ticketLog(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.ticketLog(body(b)));
    }

    @PostMapping("/wms_inventory/v62/ticket/log/page")
    public Result<Map<String, Object>> ticketLogPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.ticketLogPage(body(b)));
    }

    // ---------------- F-09 运维看板 ----------------

    @PostMapping("/wms_inventory/v62/dashboard/overview")
    public Result<Map<String, Object>> dashboardOverview(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.dashboardOverview(body(b)));
    }

    // ---------------- F-10 只读 CSV 导出 ----------------

    @PostMapping("/wms_inventory/v62/export/csv")
    public Result<Map<String, Object>> exportCsv(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.exportCsv(body(b)));
    }
}
