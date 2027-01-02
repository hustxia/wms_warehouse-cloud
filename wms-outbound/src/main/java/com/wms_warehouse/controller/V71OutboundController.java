package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V71FulfillmentBoardService;
import com.wms_warehouse.service.V71OutboundSlaService;
import com.wms_warehouse.service.V71RepickService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V7.1 履约时效与短拣闭环统一入口（网关 /wms_outbound_order/** → wms-outbound，无需改网关路由）。
 *
 * <p>权限点见 {@code V71OutboundApiPerms}（fail-closed，17 个端点）：
 * sla=承诺时效与口径配置/判定扫描、repick=短拣补拣闭环/缺货关闭、board=履约看板。
 * <p>铁律：本控制器任何端点都不写库存数量（库存唯一入口是 InventoryCoreService，仅经内部接口调用）。
 */
@RestController
public class V71OutboundController {

    private static final String BASE = "/wms_outbound_order/v71";

    @Autowired
    private V71OutboundSlaService slaService;
    @Autowired
    private V71RepickService repickService;
    @Autowired
    private V71FulfillmentBoardService boardService;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    private static Map<String, Object> idBody(String id) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("id", id);
        return b;
    }

    // ---------------- F-01 元数据 / 时效口径配置 / 承诺时效 ----------------

    @GetMapping(BASE + "/meta")
    public Result<Map<String, Object>> meta() {
        Map<String, Object> out = new LinkedHashMap<>(slaService.meta());
        out.put("repick", repickService.meta());
        return Result.ok(out);
    }

    @PostMapping(BASE + "/policy/page")
    public Result<Map<String, Object>> policyPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(slaService.policyPage(body(b)));
    }

    @PostMapping(BASE + "/policy/save")
    public Result<Map<String, Object>> policySave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(slaService.policySave(body(b)));
    }

    @PostMapping(BASE + "/sla/create")
    public Result<Map<String, Object>> slaCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(slaService.slaCreate(body(b)));
    }

    @PostMapping(BASE + "/sla/page")
    public Result<Map<String, Object>> slaPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(slaService.slaPage(body(b)));
    }

    @GetMapping(BASE + "/sla/detail")
    public Result<Map<String, Object>> slaDetail(@RequestParam("id") String id) {
        return Result.ok(slaService.slaDetail(idBody(id)));
    }

    // ---------------- F-02 时效判定与预警（扫描 + 只追加超时日志） ----------------

    @PostMapping(BASE + "/sla/scan")
    public Result<Map<String, Object>> slaScan(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(slaService.slaScan(body(b)));
    }

    @PostMapping(BASE + "/sla/breach/page")
    public Result<Map<String, Object>> breachPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(slaService.breachPage(body(b)));
    }

    // ---------------- F-03 短拣确认与补拣闭环 ----------------

    @PostMapping(BASE + "/repick/confirm")
    public Result<Map<String, Object>> repickConfirm(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.confirmShort(body(b)));
    }

    @PostMapping(BASE + "/repick/assign")
    public Result<Map<String, Object>> repickAssign(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.assign(body(b)));
    }

    @PostMapping(BASE + "/repick/done")
    public Result<Map<String, Object>> repickDone(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.done(body(b)));
    }

    @PostMapping(BASE + "/repick/cancel")
    public Result<Map<String, Object>> repickCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.cancel(body(b)));
    }

    @PostMapping(BASE + "/repick/page")
    public Result<Map<String, Object>> repickPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.repickPage(body(b)));
    }

    @GetMapping(BASE + "/repick/detail")
    public Result<Map<String, Object>> repickDetail(@RequestParam("id") String id) {
        return Result.ok(repickService.repickDetail(idBody(id)));
    }

    // ---------------- F-04 缺货关闭（放弃补拣，不改发运状态） ----------------

    @PostMapping(BASE + "/repick/stockout-close")
    public Result<Map<String, Object>> stockoutClose(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.stockoutClose(body(b)));
    }

    @PostMapping(BASE + "/stockout/page")
    public Result<Map<String, Object>> stockoutPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(repickService.stockoutPage(body(b)));
    }

    // ---------------- F-05 履约看板 ----------------

    @PostMapping(BASE + "/board")
    public Result<Map<String, Object>> board(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(boardService.board(body(b)));
    }
}
