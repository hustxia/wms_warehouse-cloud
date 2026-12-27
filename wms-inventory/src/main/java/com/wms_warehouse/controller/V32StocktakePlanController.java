package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V32StocktakePlanService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.2 F-10：盘点计划与内部 PDA 录实盘入口。 */
@RestController
public class V32StocktakePlanController {

    @Autowired
    private V32StocktakePlanService planService;

    @PostMapping("/wms_stocktake_plan/page")
    public Result<Map<String, Object>> page(@RequestBody Map<String, Object> body) {
        Object en = body.get("enabled");
        return Result.ok(planService.page(num(body.get("pageNum")), num(body.get("pageSize")),
                en == null ? null : Integer.valueOf(String.valueOf(en))));
    }

    @PostMapping("/wms_stocktake_plan")
    public Result<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        return Result.ok(planService.save(body, true));
    }

    @PutMapping("/wms_stocktake_plan")
    public Result<Map<String, Object>> update(@RequestBody Map<String, Object> body) {
        return Result.ok(planService.save(body, false));
    }

    @DeleteMapping("/wms_stocktake_plan/{id}")
    public Result<Map<String, Object>> delete(@PathVariable("id") Long id) {
        return Result.ok(planService.delete(id));
    }

    @PostMapping("/wms_stocktake_plan/{id}/generate")
    public Result<Map<String, Object>> generate(@PathVariable("id") Long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        String rid = body == null ? null : str(body.get("requestId"));
        return Result.ok(planService.generate(id, rid));
    }

    @GetMapping("/wms_stocktake_plan/{id}/report")
    public Result<Map<String, Object>> report(@PathVariable("id") Long id) {
        return Result.ok(planService.report(id));
    }

    @PostMapping("/internal/pda/stocktake-count")
    public Result<Map<String, Object>> internalCount(@RequestBody Map<String, Object> body) {
        return Result.ok(planService.blindOrDynamicCount(body));
    }

    private static Integer num(Object o) {
        return o == null ? null : Integer.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
