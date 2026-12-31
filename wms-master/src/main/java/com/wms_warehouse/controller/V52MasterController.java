package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V52MasterService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.Set;

/**
 * V5.2 主数据基座统一入口（网关 /wms_master/** → wms-master）。
 * 权限点见 {@code V52ApiPerms}：supplier/customer/carrier/pack-unit/team/staff 的 page|save|delete、
 * location/page|save、temp-check 全部映射到 wms:v5:md（fail-closed）。
 */
@RestController
public class V52MasterController {

    private static final Set<String> RESOURCES = Set.of("supplier", "customer", "carrier", "pack-unit", "team", "staff");

    @Autowired
    private V52MasterService masterService;

    @GetMapping("/wms_master/v52/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(masterService.meta());
    }

    @PostMapping("/wms_master/v52/{res}/{action}")
    public Result<Map<String, Object>> crud(@PathVariable("res") String res,
                                            @PathVariable("action") String action,
                                            @RequestBody(required = false) Map<String, Object> body) {
        if (!RESOURCES.contains(res)) {
            throw new com.wms_warehouse.common.exception.BusinessException(
                    com.wms_warehouse.common.result.BizCode.BIZ_FAIL, "未知主数据资源：" + res);
        }
        Map<String, Object> b = body == null ? Map.of() : body;
        return switch (action) {
            case "page" -> Result.ok(masterService.page(res, b));
            case "save" -> Result.ok(masterService.save(res, b));
            case "delete" -> Result.ok(masterService.delete(res, b));
            default -> throw new com.wms_warehouse.common.exception.BusinessException(
                    com.wms_warehouse.common.result.BizCode.BIZ_FAIL, "未知操作：" + action);
        };
    }

    @PostMapping("/wms_master/v52/location/page")
    public Result<Map<String, Object>> locationPage(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(masterService.locationPage(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_master/v52/location/save")
    public Result<Map<String, Object>> locationSave(@RequestBody Map<String, Object> body) {
        return Result.ok(masterService.locationSave(body == null ? Map.of() : body));
    }

    @PostMapping("/wms_master/v52/temp-check")
    public Result<Map<String, Object>> tempCheck(@RequestBody Map<String, Object> body) {
        return Result.ok(masterService.tempCheck(body == null ? Map.of() : body));
    }
}
