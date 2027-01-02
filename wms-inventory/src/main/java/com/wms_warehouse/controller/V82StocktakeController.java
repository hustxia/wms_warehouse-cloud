package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V82StocktakeDiffService;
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
 * V8.2 盘点差异审核闭环统一入口（网关 /wms_inventory/** → wms-inventory）。权限点见 {@code V82ApiPerms}。
 *
 * <p>闭环：盘点差异 → 差异行 + 原因码 → 提交审核（sys_flow_def flow_code=wms_stocktake_diff）→
 * 审核通过 → 生成盘点调整单并按已审差异调库存（InventoryCoreService）。
 *
 * <p>写端点全部 requestId 幂等，重放返回 {@code replayed=true}；只有 {@code /diff/adjust} 会改库存数量，
 * {@code /diff/approve}、{@code /diff/reject} 等只改状态与原因码。
 */
@RestController
public class V82StocktakeController {

    @Autowired
    private V82StocktakeDiffService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-00 元数据（枚举 / 原因码字典 / 审批流配置状态 / 口径） ----------------

    @GetMapping("/wms_inventory/v82/stocktake/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-01 差异原因码字典（列转行配置，加原因码零 DDL） ----------------

    @PostMapping("/wms_inventory/v82/stocktake/reason/page")
    public Result<Map<String, Object>> reasonPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.reasonPage(body(b)));
    }

    @PostMapping("/wms_inventory/v82/stocktake/reason/save")
    public Result<Map<String, Object>> reasonSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.reasonSave(body(b)));
    }

    @PostMapping("/wms_inventory/v82/stocktake/reason/toggle")
    public Result<Map<String, Object>> reasonToggle(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.reasonToggle(body(b)));
    }

    // ---------------- F-02 差异行（从盘点明细生成；数量字段只读） ----------------

    @PostMapping("/wms_inventory/v82/stocktake/diff/sync")
    public Result<Map<String, Object>> diffSync(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffSync(body(b)));
    }

    @PostMapping("/wms_inventory/v82/stocktake/diff/page")
    public Result<Map<String, Object>> diffPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffPage(body(b)));
    }

    // ---------------- F-03 打原因码（只改原因码与状态，不改数量） ----------------

    @PostMapping("/wms_inventory/v82/stocktake/diff/reason")
    public Result<Map<String, Object>> diffMarkReason(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffMarkReason(body(b)));
    }

    // ---------------- F-04 提交审核 / 审核通过 / 驳回 / 审批轨迹 ----------------

    @PostMapping("/wms_inventory/v82/stocktake/diff/submit")
    public Result<Map<String, Object>> diffSubmit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffSubmit(body(b)));
    }

    @PostMapping("/wms_inventory/v82/stocktake/diff/approve")
    public Result<Map<String, Object>> diffApprove(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffApprove(body(b)));
    }

    @PostMapping("/wms_inventory/v82/stocktake/diff/reject")
    public Result<Map<String, Object>> diffReject(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffReject(body(b)));
    }

    @GetMapping("/wms_inventory/v82/stocktake/diff/flow")
    public Result<Map<String, Object>> diffFlow(@RequestParam("diffId") Long diffId) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("diffId", diffId);
        return Result.ok(svc.diffFlow(b));
    }

    // ---------------- F-06 解冻（存在未审差异 → 40821，不静默通过） ----------------

    @PostMapping("/wms_inventory/v82/stocktake/{id}/unfreeze")
    public Result<Map<String, Object>> unfreeze(@PathVariable("id") Long id,
                                                @RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.unfreeze(id, body(b)));
    }

    // ---------------- F-07 生成盘点调整单（唯一改库存数量的端点） ----------------

    @PostMapping("/wms_inventory/v82/stocktake/diff/adjust")
    public Result<Map<String, Object>> diffAdjust(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffAdjust(body(b)));
    }
}
