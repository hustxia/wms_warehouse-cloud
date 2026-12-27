package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V32OrderPoolService;
import com.wms_warehouse.service.V32PackLoadService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.2 F-03/F-04：打包称重贴标与集货装车。 */
@RestController
public class V32PackLoadController {

    @Autowired
    private V32PackLoadService packLoadService;

    @Autowired
    private V32OrderPoolService orderPoolService;

    @PostMapping("/wms_outbound_order/pools")
    public Result<Map<String, Object>> pools(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        return Result.ok(orderPoolService.pools(numLong(req.get("warehouseId")), str(req.get("poolType"))));
    }

    @PostMapping("/wms_outbound_order/{id}/priority")
    public Result<Map<String, Object>> priority(@PathVariable("id") Long id,
                                                @RequestBody Map<String, Object> body) {
        Object p = body.get("priority");
        return Result.ok(orderPoolService.priority(id, p == null ? null : Integer.valueOf(String.valueOf(p))));
    }

    @PostMapping("/wms_package/page")
    public Result<Map<String, Object>> packagePage(@RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.packagePage(num(body.get("pageNum")), num(body.get("pageSize")),
                numLong(body.get("orderId")), str(body.get("status"))));
    }

    @PostMapping("/wms_package")
    public Result<Map<String, Object>> packageCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.packageCreate(body));
    }

    @PostMapping("/wms_package/{id}/weight")
    public Result<Map<String, Object>> packageWeight(@PathVariable("id") Long id,
                                                     @RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.packageWeight(id, body));
    }

    @PostMapping("/wms_package/{id}/label")
    public Result<Map<String, Object>> packageLabel(@PathVariable("id") Long id,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(packLoadService.packageLabel(id, body == null ? Map.of() : body));
    }

    @PostMapping("/wms_load_order/page")
    public Result<Map<String, Object>> loadPage(@RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.loadPage(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("status"))));
    }

    @PostMapping("/wms_load_order")
    public Result<Map<String, Object>> loadCreate(@RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.loadCreate(body));
    }

    @GetMapping("/wms_load_order/{id}/items")
    public Result<Map<String, Object>> loadItems(@PathVariable("id") Long id) {
        return Result.ok(packLoadService.loadItems(id));
    }

    @PostMapping("/wms_load_order/{id}/items")
    public Result<Map<String, Object>> loadAddItems(@PathVariable("id") Long id,
                                                    @RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.loadAddItems(id, body));
    }

    @PostMapping("/wms_load_order/{id}/seal")
    public Result<Map<String, Object>> loadSeal(@PathVariable("id") Long id,
                                                @RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.loadSeal(id, body));
    }

    @PostMapping("/wms_load_order/{id}/ship")
    public Result<Map<String, Object>> loadShip(@PathVariable("id") Long id,
                                                @RequestBody Map<String, Object> body) {
        return Result.ok(packLoadService.loadShip(id, body));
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
