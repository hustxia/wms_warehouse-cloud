package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V41TransferService;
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
 * V4.1 仓间调拨统一入口（路径挂在既有网关前缀 /wms_inventory/** 下，无需改路由表）。
 * 权限点见 {@code V41ApiPerms}：transfer=调拨单读写与全部动作，transit=在途查询，diff=差异查询与处理。
 */
@RestController
public class V41Controller {

    @Autowired
    private V41TransferService transferService;

    // ---------------- F-01 调拨单 ----------------

    @PostMapping("/wms_inventory/v41/transfer/create")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.create(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v41/transfer/approve")
    public Result<Map<String, Object>> approve(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.approve(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v41/transfer/cancel")
    public Result<Map<String, Object>> cancel(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.cancel(body == null ? Map.of() : body));
    }

    // ---------------- F-02 / F-03 / F-04 出库 / 入库 / 短少 / 差异处理 ----------------

    @PostMapping("/wms_inventory/v41/transfer/out")
    public Result<Map<String, Object>> out(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.out(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v41/transfer/receive")
    public Result<Map<String, Object>> receive(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.receive(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v41/transfer/shortage")
    public Result<Map<String, Object>> shortage(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.shortage(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_inventory/v41/transfer/resolve")
    public Result<Map<String, Object>> resolve(@RequestBody Map<String, Object> body) {
        return Result.ok(transferService.resolve(body == null ? Map.of() : body));
    }

    // ---------------- F-05 查询 ----------------

    @PostMapping("/wms_inventory/v41/transfer/page")
    public Result<Map<String, Object>> page(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(transferService.page(body == null ? Map.of() : body));
    }

    @GetMapping("/wms_inventory/v41/transfer/{id}")
    public Result<Map<String, Object>> detail(@PathVariable("id") Long id) {
        return Result.ok(transferService.detail(id));
    }

    @GetMapping("/wms_inventory/v41/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(transferService.meta());
    }

    @PostMapping("/wms_inventory/v41/transit/page")
    public Result<Map<String, Object>> transitPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(transferService.transitPage(body == null ? Map.of() : body));
    }

    @GetMapping("/wms_inventory/v41/transit/summary")
    public Result<Map<String, Object>> transitSummary(@RequestParam(value = "ownerId", required = false) Long ownerId) {
        Map<String, Object> param = new LinkedHashMap<>();
        if (ownerId != null) {
            param.put("ownerId", ownerId);
        }
        return Result.ok(transferService.transitSummary(param));
    }

    @PostMapping("/wms_inventory/v41/diff/page")
    public Result<Map<String, Object>> diffPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(transferService.diffPage(body == null ? Map.of() : body));
    }
}
