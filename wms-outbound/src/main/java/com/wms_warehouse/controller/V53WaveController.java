package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V53WaveService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.3 M11-1：波次模板入口（网关 /wms_wave/** → wms-outbound）。
 * 权限点见 {@code V53ApiPerms}：/wms_wave/v53/** → wms:v5:ops。
 */
@RestController
public class V53WaveController {

    @Autowired
    private V53WaveService svc;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? Map.of() : b;
    }

    @PostMapping("/wms_wave/v53/template/save")
    public Result<Map<String, Object>> templateSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.templateSave(body(b)));
    }

    @PostMapping("/wms_wave/v53/template/page")
    public Result<Map<String, Object>> templatePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.templatePage(body(b)));
    }

    @PostMapping("/wms_wave/v53/template/delete")
    public Result<Map<String, Object>> templateDelete(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.templateDelete(body(b)));
    }

    @PostMapping("/wms_wave/v53/generate")
    public Result<Map<String, Object>> generate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(svc.generateByTemplate(body(b)));
    }
}
