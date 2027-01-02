package com.wms_warehouse.controller;

import com.wms_warehouse.common.log.Log;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V80OutboundSnService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V8.0 M10-8 序列号分配与拣货/复核校验（网关：/wms_outbound_order/** → wms-outbound，既有路由已覆盖）。
 *
 * <p>只操作 SN 台账 {@code wms_sn_registry}，<b>不动库存数量</b>；
 * 与既有拣货/复核主流程的强制接入点见设计文档「待接入钩子 H-2 / H-3」，本版未接线，
 * 因此既有拣货流程的默认行为完全不变。
 */
@Tag(name = "V8.0 序列号分配与校验", description = "SN 分配 / 拣货复核校验 / 单据 SN 回显")
@RestController
public class V80OutboundSnController {

    private static final String BASE = "/wms_outbound_order/v80/sn";

    @Autowired
    private V80OutboundSnService snService;

    @Operation(summary = "为单据分配 SN（requestId 幂等，重放返回 replayed:true）")
    @Log(title = "V8.0 序列号分配", type = "UPDATE")
    @PostMapping(BASE + "/allocate")
    public Result<Map<String, Object>> allocate(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> m = body == null ? new LinkedHashMap<>() : body;
        Object rid = m.get("requestId");
        return Result.ok(snService.allocate(m, rid == null ? null : String.valueOf(rid)));
    }

    @Operation(summary = "拣货/复核 SN 校验（只读；is_serial=1 时少扫拦截）")
    @PostMapping(BASE + "/verify")
    public Result<Map<String, Object>> verify(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(snService.verify(body == null ? new LinkedHashMap<>() : body));
    }

    @Operation(summary = "某单据已分配的 SN 列表")
    @GetMapping(BASE + "/list")
    public Result<List<Map<String, Object>>> list(@RequestParam(value = "docNo", required = false) String docNo,
                                                  @RequestParam(value = "skuId", required = false) Long skuId) {
        return Result.ok(snService.allocatedList(docNo, skuId));
    }
}
