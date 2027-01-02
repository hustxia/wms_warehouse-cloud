package com.wms_warehouse.controller;

import com.wms_warehouse.common.log.Log;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V71InboundService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V7.1 收货-上架闭环补强统一入口（网关：/wms_receipt_record/** 与 /wms_putaway_task/** → wms-inbound）。
 *
 * <p>F-01 收货容差配置（CRUD + 分页） / F-02 收货容差校验（决策落只追加日志） /
 * F-03 收货差异登记与处理闭环 / F-04 上架执行与覆盖留痕 / F-05 汇总看板。
 * 权限点见 {@link com.wms_warehouse.common.auth.V71InboundApiPerms}（tolerance / diff / putaway / stats）。
 */
@RestController
public class V71InboundController {

    private static final String BASE = "/wms_receipt_record/v71";
    private static final String PUTAWAY = "/wms_putaway_task/v71";

    @Autowired
    private V71InboundService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-01 元数据 + 收货容差配置 ----------------
    @GetMapping(BASE + "/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    @PostMapping(BASE + "/tolerance/page")
    public Result<Map<String, Object>> tolerancePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.tolerancePage(body(b)));
    }

    @GetMapping(BASE + "/tolerance/detail")
    public Result<Map<String, Object>> toleranceDetail(@RequestParam("id") String id) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        return Result.ok(svc.toleranceDetail(b));
    }

    @Log(title = "V7.1 收货容差规则", type = "INSERT")
    @PostMapping(BASE + "/tolerance")
    public Result<Map<String, Object>> toleranceCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.toleranceSave(body(b), true));
    }

    @Log(title = "V7.1 收货容差规则", type = "UPDATE")
    @PutMapping(BASE + "/tolerance")
    public Result<Map<String, Object>> toleranceUpdate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.toleranceSave(body(b), false));
    }

    @Log(title = "V7.1 收货容差规则", type = "UPDATE")
    @PostMapping(BASE + "/tolerance/status")
    public Result<Map<String, Object>> toleranceStatus(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.toleranceStatus(Long.valueOf(String.valueOf(m.get("id"))),
                m.get("status") == null ? null : String.valueOf(m.get("status"))));
    }

    @Log(title = "V7.1 收货容差规则", type = "DELETE")
    @DeleteMapping(BASE + "/tolerance/{id}")
    public Result<Map<String, Object>> toleranceRemove(@PathVariable("id") Long id) {
        return Result.ok(svc.toleranceRemove(id));
    }

    // ---------------- F-02 收货容差校验 + 只追加决策日志 ----------------
    @PostMapping(BASE + "/tolerance/check")
    public Result<Map<String, Object>> toleranceCheck(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.toleranceCheck(body(b)));
    }

    @PostMapping(BASE + "/tolerance/log/page")
    public Result<Map<String, Object>> toleranceLogPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.toleranceLogPage(body(b)));
    }

    // ---------------- F-03 收货差异登记与处理闭环 ----------------
    @Log(title = "V7.1 收货差异", type = "INSERT")
    @PostMapping(BASE + "/diff/register")
    public Result<Map<String, Object>> diffRegister(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffRegister(body(b)));
    }

    @PostMapping(BASE + "/diff/page")
    public Result<Map<String, Object>> diffPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffPage(body(b)));
    }

    @Log(title = "V7.1 收货差异", type = "UPDATE")
    @PostMapping(BASE + "/diff/handle")
    public Result<Map<String, Object>> diffHandle(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.diffHandle(body(b)));
    }

    // ---------------- F-04 上架执行与覆盖留痕 ----------------
    @Log(title = "V7.1 上架覆盖", type = "UPDATE")
    @PostMapping(PUTAWAY + "/override/execute")
    public Result<Map<String, Object>> overrideExecute(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.overrideExecute(body(b)));
    }

    @PostMapping(PUTAWAY + "/override/page")
    public Result<Map<String, Object>> overridePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.overridePage(body(b)));
    }

    // ---------------- F-05 汇总看板 ----------------
    @PostMapping(BASE + "/stats/summary")
    public Result<Map<String, Object>> statsSummary(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.statsSummary(body(b)));
    }
}
