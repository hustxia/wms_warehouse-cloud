package com.wms_warehouse.pda.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.service.V32TaskDispatchService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.2 F-06/F-10：任务看板调度与 PDA 盲盘录实盘。 */
@RestController
public class V32DispatchController {

    @Autowired
    private V32TaskDispatchService dispatchService;

    @PostMapping("/pda/tasks/board")
    public Result<Map<String, Object>> board(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        return Result.ok(dispatchService.board(numLong(req.get("warehouseId")), str(req.get("taskType")),
                str(req.get("status")), str(req.get("assignee"))));
    }

    @PostMapping("/pda/tasks/reassign")
    public Result<Map<String, Object>> reassign(@RequestBody Map<String, Object> body) {
        return Result.ok(dispatchService.reassign(numLong(body.get("poolId")), str(body.get("assignee"))));
    }

    @PostMapping("/pda/tasks/reclaim")
    public Result<Map<String, Object>> reclaim(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        return Result.ok(dispatchService.reclaim(num(req.get("timeoutMinutes")), numLong(req.get("warehouseId"))));
    }

    @PostMapping("/pda/tasks/performance")
    public Result<Map<String, Object>> performance(@RequestBody(required = false) Map<String, Object> body) {
        Map<String, Object> req = body == null ? Map.of() : body;
        return Result.ok(dispatchService.performance(numLong(req.get("warehouseId"))));
    }

    @PostMapping("/pda/stocktake/scan")
    public Result<Map<String, Object>> stocktakeScan(@RequestBody Map<String, Object> body) {
        return Result.ok(dispatchService.stocktakeScan(body));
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
