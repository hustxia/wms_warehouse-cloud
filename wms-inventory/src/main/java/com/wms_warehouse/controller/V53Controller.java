package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V53OpsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.3 作业补缺与审批挂载统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V53ApiPerms}：ops（作业）/ audit（治理）/ pda（移动端）。
 */
@RestController
public class V53Controller {

    @Autowired
    private V53OpsService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? Map.of() : b;
    }

    // ---------------- 元数据 ----------------

    @GetMapping("/wms_inventory/v53/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-02 / F-03 调拨申请与审批 ----------------

    @PostMapping("/wms_inventory/v53/transfer-apply/create")
    public Result<Map<String, Object>> applyCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.applyCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v53/transfer-apply/submit")
    public Result<Map<String, Object>> applySubmit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.applySubmit(body(b)));
    }

    @PostMapping("/wms_inventory/v53/transfer-apply/cancel")
    public Result<Map<String, Object>> applyCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.applyCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v53/transfer-apply/approve")
    public Result<Map<String, Object>> applyApprove(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.applyApprove(body(b)));
    }

    @PostMapping("/wms_inventory/v53/transfer-apply/page")
    public Result<Map<String, Object>> applyPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.applyPage(body(b)));
    }

    @GetMapping("/wms_inventory/v53/transfer-apply/{id}")
    public Result<Map<String, Object>> applyDetail(@PathVariable("id") Long id) {
        return Result.ok(svc.applyDetail(id));
    }

    // ---------------- F-04 货主调拨 ----------------

    @PostMapping("/wms_inventory/v53/owner-transfer/create")
    public Result<Map<String, Object>> ownerTransferCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.ownerTransferCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v53/owner-transfer/page")
    public Result<Map<String, Object>> ownerTransferPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.ownerTransferPage(body(b)));
    }

    // ---------------- F-05 补货任务 ----------------

    @PostMapping("/wms_inventory/v53/replenish/create")
    public Result<Map<String, Object>> replenishCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.replenishCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v53/replenish/execute")
    public Result<Map<String, Object>> replenishExecute(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.replenishExecute(body(b)));
    }

    @PostMapping("/wms_inventory/v53/replenish/cancel")
    public Result<Map<String, Object>> replenishCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.replenishCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v53/replenish/page")
    public Result<Map<String, Object>> replenishPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.replenishPage(body(b)));
    }

    // ---------------- F-07 下架任务 ----------------

    @PostMapping("/wms_inventory/v53/off-shelf/create")
    public Result<Map<String, Object>> offShelfCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.offShelfCreate(body(b)));
    }

    @PostMapping("/wms_inventory/v53/off-shelf/execute")
    public Result<Map<String, Object>> offShelfExecute(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.offShelfExecute(body(b)));
    }

    @PostMapping("/wms_inventory/v53/off-shelf/cancel")
    public Result<Map<String, Object>> offShelfCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.offShelfCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v53/off-shelf/page")
    public Result<Map<String, Object>> offShelfPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.offShelfPage(body(b)));
    }

    // ---------------- F-06 库位整理 ----------------

    @PostMapping("/wms_inventory/v53/loc-clean/suggest")
    public Result<Map<String, Object>> locCleanSuggest(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.locCleanSuggest(body(b)));
    }

    @PostMapping("/wms_inventory/v53/loc-clean/confirm")
    public Result<Map<String, Object>> locCleanConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.locCleanConfirm(body(b)));
    }

    @PostMapping("/wms_inventory/v53/loc-clean/cancel")
    public Result<Map<String, Object>> locCleanCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.locCleanCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v53/loc-clean/page")
    public Result<Map<String, Object>> locCleanPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.locCleanPage(body(b)));
    }

    @GetMapping("/wms_inventory/v53/loc-clean/{id}")
    public Result<Map<String, Object>> locCleanDetail(@PathVariable("id") Long id) {
        return Result.ok(svc.locCleanDetail(id));
    }

    // ---------------- F-09 拣货任务合并 ----------------

    @PostMapping("/wms_inventory/v53/pick/merge-candidates")
    public Result<Map<String, Object>> pickMergeCandidates(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickMergeCandidates(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pick/merge")
    public Result<Map<String, Object>> pickMerge(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickMerge(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pick/merge/finish")
    public Result<Map<String, Object>> pickMergeFinish(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickMergeFinish(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pick/merge/cancel")
    public Result<Map<String, Object>> pickMergeCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickMergeCancel(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pick/merge/page")
    public Result<Map<String, Object>> pickMergePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pickMergePage(body(b)));
    }

    // ---------------- F-10 / F-11 / F-12 PDA ----------------

    @GetMapping("/wms_inventory/v53/pda/blind-receive/{inboundOrderNo}")
    public Result<Map<String, Object>> blindLookup(@PathVariable("inboundOrderNo") String inboundOrderNo) {
        return Result.ok(svc.blindLookup(inboundOrderNo));
    }

    @PostMapping("/wms_inventory/v53/pda/blind-receive/submit")
    public Result<Map<String, Object>> blindSubmit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.blindSubmit(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pda/blind-receive/page")
    public Result<Map<String, Object>> blindPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.blindPage(body(b)));
    }

    @GetMapping("/wms_inventory/v53/pda/return/scan")
    public Result<Map<String, Object>> returnScan(@RequestParam("rmaNo") String rmaNo) {
        return Result.ok(svc.pdaReturnScan(rmaNo));
    }

    @PostMapping("/wms_inventory/v53/pda/return/receive")
    public Result<Map<String, Object>> returnReceive(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pdaReturnReceive(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pda/return/putaway")
    public Result<Map<String, Object>> returnPutaway(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pdaReturnPutaway(body(b)));
    }

    @GetMapping("/wms_inventory/v53/pda/replenish/tasks")
    public Result<Map<String, Object>> pdaReplenishTasks(@RequestParam(value = "status", required = false) String status) {
        return Result.ok(svc.pdaReplenishTasks(status));
    }

    @PostMapping("/wms_inventory/v53/pda/replenish/scan")
    public Result<Map<String, Object>> pdaReplenishScan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pdaReplenishScan(body(b)));
    }

    @PostMapping("/wms_inventory/v53/pda/replenish/confirm")
    public Result<Map<String, Object>> pdaReplenishConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.pdaReplenishConfirm(body(b)));
    }

    // ---------------- F-16 / F-14 / F-15 / F-13 治理 ----------------

    @PostMapping("/wms_inventory/v53/escalation/rule/save")
    public Result<Map<String, Object>> escalationRuleSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.escalationRuleSave(body(b)));
    }

    @PostMapping("/wms_inventory/v53/escalation/rule/page")
    public Result<Map<String, Object>> escalationRulePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.escalationRulePage(body(b)));
    }

    @PostMapping("/wms_inventory/v53/escalation/run")
    public Result<Map<String, Object>> escalationRun(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.escalationRun(body(b)));
    }

    @PostMapping("/wms_inventory/v53/audit/page")
    public Result<Map<String, Object>> auditPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.auditPage(body(b)));
    }

    @GetMapping("/wms_inventory/v53/report/error-rate")
    public Result<Map<String, Object>> errorRate(@RequestParam(value = "warehouseId", required = false) Long warehouseId,
                                                 @RequestParam(value = "days", required = false) Integer days) {
        return Result.ok(svc.errorRate(warehouseId, days));
    }

    @PostMapping("/wms_inventory/v53/wh-auth/list")
    public Result<Map<String, Object>> whAuthList(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.whAuthList(body(b)));
    }

    @PostMapping("/wms_inventory/v53/wh-auth/save")
    public Result<Map<String, Object>> whAuthSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.whAuthSave(body(b)));
    }

    @PostMapping("/wms_inventory/v53/wh-auth/revoke")
    public Result<Map<String, Object>> whAuthRevoke(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.whAuthRevoke(body(b)));
    }
}
