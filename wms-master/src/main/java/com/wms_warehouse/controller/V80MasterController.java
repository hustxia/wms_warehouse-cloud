package com.wms_warehouse.controller;

import com.wms_warehouse.common.log.Log;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V80MasterService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V8.0 维度收口统一入口（网关：/wms_master/** → wms-master，既有路由已覆盖，无需改网关）。
 *
 * <p>M2-12 组织主数据（CRUD + 单据 org 过滤 + 单据组织归属）；
 * M1-11 包装单位换算（CRUD + 折算）；M1-13 序列号规则（CRUD + 生成）。
 * 权限点见 {@link com.wms_warehouse.common.auth.V80MasterApiPerms}：org / pack / sn 三组（fail-closed）。
 */
@RestController
public class V80MasterController {

    private static final String BASE = "/wms_master/v80";

    @Autowired
    private V80MasterService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? new LinkedHashMap<>() : b;
    }

    private static String rid(Map<String, Object> b) {
        Object v = b.get("requestId");
        return v == null ? null : String.valueOf(v);
    }

    // ---------------- 元数据 + 当前用户组织范围 ----------------

    @GetMapping(BASE + "/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(svc.meta());
    }

    @GetMapping(BASE + "/org/scope")
    public Result<Map<String, Object>> orgScope() {
        return Result.ok(svc.orgScope());
    }

    // ---------------- M2-12 组织主数据 ----------------

    @PostMapping(BASE + "/org/page")
    public Result<Map<String, Object>> orgPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.orgPage(body(b)));
    }

    @Log(title = "V8.0 组织主数据", type = "INSERT")
    @PostMapping(BASE + "/org/save")
    public Result<Map<String, Object>> orgSave(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.orgSave(m, rid(m)));
    }

    @Log(title = "V8.0 组织主数据", type = "DELETE")
    @PostMapping(BASE + "/org/delete")
    public Result<Map<String, Object>> orgDelete(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.orgRemove(m, rid(m)));
    }

    @Log(title = "V8.0 组织主数据", type = "UPDATE")
    @PostMapping(BASE + "/org/default")
    public Result<Map<String, Object>> orgDefault(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.orgSetDefault(m, rid(m)));
    }

    // ---------------- M2-12 单据组织维度 ----------------

    @PostMapping(BASE + "/org/doc/page")
    public Result<Map<String, Object>> docPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.docPage(body(b)));
    }

    @Log(title = "V8.0 单据组织归属", type = "UPDATE")
    @PostMapping(BASE + "/org/doc/bind")
    public Result<Map<String, Object>> docBind(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.docBindOrg(m, rid(m)));
    }

    // ---------------- M1-11 包装单位换算 ----------------

    @PostMapping(BASE + "/pack-conv/page")
    public Result<Map<String, Object>> packPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.packConvPage(body(b)));
    }

    @Log(title = "V8.0 包装换算", type = "INSERT")
    @PostMapping(BASE + "/pack-conv/save")
    public Result<Map<String, Object>> packSave(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.packConvSave(m, rid(m)));
    }

    @Log(title = "V8.0 包装换算", type = "DELETE")
    @PostMapping(BASE + "/pack-conv/delete")
    public Result<Map<String, Object>> packDelete(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.packConvRemove(m, rid(m)));
    }

    @PostMapping(BASE + "/pack-conv/resolve")
    public Result<Map<String, Object>> packResolve(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.packResolve(body(b)));
    }

    // ---------------- M1-13 序列号规则与生成 ----------------

    @PostMapping(BASE + "/sn-rule/page")
    public Result<Map<String, Object>> snRulePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.snRulePage(body(b)));
    }

    @Log(title = "V8.0 序列号规则", type = "INSERT")
    @PostMapping(BASE + "/sn-rule/save")
    public Result<Map<String, Object>> snRuleSave(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.snRuleSave(m, rid(m)));
    }

    @Log(title = "V8.0 序列号规则", type = "DELETE")
    @PostMapping(BASE + "/sn-rule/delete")
    public Result<Map<String, Object>> snRuleDelete(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.snRuleRemove(m, rid(m)));
    }

    @Log(title = "V8.0 序列号生成", type = "INSERT")
    @PostMapping(BASE + "/sn/generate")
    public Result<Map<String, Object>> snGenerate(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> m = body(b);
        return Result.ok(svc.snGenerate(m, rid(m)));
    }
}
