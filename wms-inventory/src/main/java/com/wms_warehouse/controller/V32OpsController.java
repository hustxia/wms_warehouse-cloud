package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V32AdjustService;
import com.wms_warehouse.service.V32ExceptionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * V3.2 F-07/F-08：统一异常单与独立库存调整单（PC 管理端入口）。
 */
@RestController
public class V32OpsController {

    @Autowired
    private V32ExceptionService exceptionService;

    @Autowired
    private V32AdjustService adjustService;

    // ---------- 异常单 ----------
    @PostMapping("/wms_exception_order/page")
    public Result<Map<String, Object>> exPage(@RequestBody Map<String, Object> body) {
        return Result.ok(exceptionService.page(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("exceptionType")), str(body.get("status")), str(body.get("refOrderNo"))));
    }

    @PostMapping("/wms_exception_order")
    public Result<Map<String, Object>> exCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(exceptionService.create(body));
    }

    @PostMapping("/wms_exception_order/{id}/{action}")
    public Result<Map<String, Object>> exAction(@PathVariable("id") Long id,
                                                @PathVariable("action") String action,
                                                @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        return Result.ok(switch (action) {
            case "assign" -> exceptionService.assign(id, req);
            case "submit" -> exceptionService.submit(id, req);
            case "approve" -> exceptionService.approve(id, req);
            case "reject" -> exceptionService.reject(id, req);
            case "resolve" -> exceptionService.resolve(id, req);
            case "close" -> exceptionService.close(id, req);
            case "flow" -> exceptionService.flow(id);
            default -> throw new com.wms_warehouse.common.exception.BusinessException(40001, "未知异常单动作：" + action);
        });
    }

    // ---------- 库存调整单 ----------
    @PostMapping("/wms_inventory_adjust/page")
    public Result<Map<String, Object>> adjPage(@RequestBody Map<String, Object> body) {
        return Result.ok(adjustService.page(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("status")), str(body.get("adjustType"))));
    }

    @PostMapping("/wms_inventory_adjust")
    public Result<Map<String, Object>> adjCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(adjustService.create(body));
    }

    @PostMapping("/wms_inventory_adjust/{id}/{action}")
    public Result<Map<String, Object>> adjAction(@PathVariable("id") Long id,
                                                 @PathVariable("action") String action,
                                                 @RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        return Result.ok(switch (action) {
            case "submit" -> adjustService.submit(id, req);
            case "approve" -> adjustService.approve(id, req);
            case "reject" -> adjustService.reject(id, req);
            case "execute" -> adjustService.execute(id, req);
            case "flow" -> adjustService.flow(id);
            default -> throw new com.wms_warehouse.common.exception.BusinessException(40001, "未知调整单动作：" + action);
        });
    }

    private static Integer num(Object o) {
        return o == null ? null : Integer.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
