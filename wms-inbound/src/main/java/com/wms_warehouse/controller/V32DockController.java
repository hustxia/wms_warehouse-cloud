package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V32DockService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.2 F-01/F-02：月台档案与预约收货。 */
@RestController
public class V32DockController {

    @Autowired
    private V32DockService dockService;

    @PostMapping("/wms_dock/page")
    public Result<Map<String, Object>> dockPage(@RequestBody Map<String, Object> body) {
        return Result.ok(dockService.dockPage(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("status")), str(body.get("dockType"))));
    }

    @PostMapping("/wms_dock")
    public Result<Map<String, Object>> dockCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(dockService.dockSave(body, true));
    }

    @PutMapping("/wms_dock")
    public Result<Map<String, Object>> dockUpdate(@RequestBody Map<String, Object> body) {
        return Result.ok(dockService.dockSave(body, false));
    }

    @PostMapping("/wms_dock/{id}/{status}")
    public Result<Map<String, Object>> dockStatus(@PathVariable("id") Long id,
                                                  @PathVariable("status") String status) {
        return Result.ok(dockService.dockStatus(id, status));
    }

    @PostMapping("/wms_receipt_appointment/page")
    public Result<Map<String, Object>> apptPage(@RequestBody Map<String, Object> body) {
        return Result.ok(dockService.appointmentPage(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("status")), numLong(body.get("inboundOrderId"))));
    }

    @PostMapping("/wms_receipt_appointment")
    public Result<Map<String, Object>> apptCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(dockService.appointmentCreate(body));
    }

    @PostMapping("/wms_receipt_appointment/{id}/{action}")
    public Result<Map<String, Object>> apptAction(@PathVariable("id") Long id,
                                                  @PathVariable("action") String action,
                                                  @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(dockService.appointmentAction(id, action, body == null ? Map.of() : body));
    }

    private static Integer num(Object o) {
        return o == null ? null : Integer.valueOf(String.valueOf(o));
    }

    private static Long numLong(Object o) {
        return o == null ? null : Long.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
