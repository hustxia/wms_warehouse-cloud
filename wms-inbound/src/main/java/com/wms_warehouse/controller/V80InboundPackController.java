package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V80InboundPackSupport;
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
 * V8.0 M1-11 包装单位换算 —— 入库侧只读端点（网关：/wms_receipt_record/** → wms-inbound，既有路由已覆盖）。
 *
 * <p>只做折算与预览，<b>不写任何表</b>，因此没有 requestId 幂等键；
 * 收货主流程的接线本版未做（见设计文档「待接入钩子 H-1」），既有 {@code receive} 语义不变。
 */
@Tag(name = "V8.0 包装换算（入库侧）", description = "只读折算：包装数量 → 基本单位数量")
@RestController
public class V80InboundPackController {

    private static final String BASE = "/wms_receipt_record/v80/pack";

    @Autowired
    private V80InboundPackSupport packSupport;

    @Operation(summary = "某 SKU 可用包装换算行")
    @GetMapping(BASE + "/conv")
    public Result<List<Map<String, Object>>> conv(@RequestParam(value = "skuId", required = false) Long skuId) {
        return Result.ok(packSupport.convList(skuId));
    }

    @Operation(summary = "折算预览：packQty × 系数 = baseQty（前端不可改写 convRate / baseQty）")
    @PostMapping(BASE + "/preview")
    public Result<Map<String, Object>> preview(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(packSupport.preview(body == null ? new LinkedHashMap<>() : body));
    }
}
