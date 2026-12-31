package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V53OutboundService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.3 M4-5：出库单审核节点入口（网关 /wms_outbound_order/** → wms-outbound）。
 * 权限点见 {@code V53ApiPerms}：/wms_outbound_order/v53/** → wms:v5:ops。
 */
@RestController
public class V53OutboundController {

    @Autowired
    private V53OutboundService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? Map.of() : b;
    }

    @PostMapping("/wms_outbound_order/v53/submit-audit")
    public Result<Map<String, Object>> submitAudit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.submitAudit(body(b)));
    }

    @PostMapping("/wms_outbound_order/v53/audit")
    public Result<Map<String, Object>> audit(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.audit(body(b)));
    }

    @PostMapping("/wms_outbound_order/v53/page")
    public Result<Map<String, Object>> page(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.page(body(b)));
    }
}
