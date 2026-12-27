package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V32AlertService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.2 F-09：预警规则、手动扫描与事件处理。 */
@RestController
public class V32AlertController {

    @Autowired
    private V32AlertService alertService;

    @PostMapping("/wms_alert_rule/page")
    public Result<Map<String, Object>> rulePage(@RequestBody Map<String, Object> body) {
        Object en = body.get("enabled");
        return Result.ok(alertService.rulePage(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("ruleType")), en == null ? null : Integer.valueOf(String.valueOf(en))));
    }

    @PostMapping("/wms_alert_rule")
    public Result<Map<String, Object>> ruleCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(alertService.ruleSave(body, true));
    }

    @PutMapping("/wms_alert_rule")
    public Result<Map<String, Object>> ruleUpdate(@RequestBody Map<String, Object> body) {
        return Result.ok(alertService.ruleSave(body, false));
    }

    @DeleteMapping("/wms_alert_rule/{id}")
    public Result<Map<String, Object>> ruleDelete(@PathVariable("id") Long id) {
        return Result.ok(alertService.ruleDelete(id));
    }

    @PostMapping("/wms_alert/scan")
    public Result<Map<String, Object>> scan(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(alertService.scan());
    }

    @PostMapping("/wms_alert_event/page")
    public Result<Map<String, Object>> eventPage(@RequestBody Map<String, Object> body) {
        return Result.ok(alertService.eventPage(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("status")), str(body.get("ruleType"))));
    }

    @PostMapping("/wms_alert_event/{id}/{action}")
    public Result<Map<String, Object>> eventAction(@PathVariable("id") Long id,
                                                   @PathVariable("action") String action) {
        return Result.ok(alertService.eventAction(id, action));
    }

    private static Integer num(Object o) {
        return o == null ? null : Integer.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
