package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V81TraceService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V8.1 单据级追溯与全链路查询统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V81ApiPerms}：trace / inbound / outbound（fail-closed）。
 *
 * <p>三个端点<b>全部只读</b>：不写库存、不写流水、不建新表，因此没有 requestId 幂等键。
 * 时间窗（默认 90 天 / 上限 180 天）与节点条数上限（默认 500 行 / 上限 2000 行）由服务端强制，
 * 越权货主/仓库一律返回空集（HTTP 200 + code 0），不返回 403/500。
 */
@RestController
public class V81TraceController {

    @Autowired
    private V81TraceService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    // ---------------- F-00 元数据与口径（节点定义 / 上限 / 数据权限范围） ----------------

    @GetMapping("/wms_inventory/v81/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    // ---------------- F-01 入库链路：入库单 → 收货 → 上架 → 流水 → 当前库存 ----------------

    @PostMapping("/wms_inventory/v81/trace/inbound")
    public Result<Map<String, Object>> traceInbound(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.inboundTrace(body(b)));
    }

    // ---------------- F-02 出库链路：出库单 → 分配 → 拣货 → 复核 → 打包 → 发运 ----------------

    @PostMapping("/wms_inventory/v81/trace/outbound")
    public Result<Map<String, Object>> traceOutbound(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.outboundTrace(body(b)));
    }
}
