package com.wms_warehouse.pda.controller;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.service.TaskPoolService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.1 F-04：任务池、指派、抢单与进度统计。 */
@RestController
@RequestMapping("/pda/tasks")
public class PdaTaskController {

    @Autowired
    private TaskPoolService taskPoolService;

    @PostMapping("/pool")
    public Result<Map<String, Object>> pool(@RequestBody Map<String, Object> body) {
        return Result.ok(taskPoolService.list(
                body.get("pageNum") == null ? null : Integer.valueOf(String.valueOf(body.get("pageNum"))),
                body.get("pageSize") == null ? null : Integer.valueOf(String.valueOf(body.get("pageSize"))),
                body.get("warehouseId") == null ? null : Long.valueOf(String.valueOf(body.get("warehouseId"))),
                str(body.get("taskType")), str(body.get("status")), str(body.get("assignee"))));
    }

    @PostMapping("/sync")
    public Result<Map<String, Object>> sync(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(taskPoolService.sync());
    }

    @PostMapping("/assign")
    public Result<Map<String, Object>> assign(@RequestBody Map<String, Object> body) {
        return Result.ok(taskPoolService.assign(Long.valueOf(String.valueOf(body.get("poolId"))),
                str(body.get("assignee"))));
    }

    @PostMapping("/claim")
    public Result<Map<String, Object>> claim(@RequestBody Map<String, Object> body) {
        String assignee = str(body.get("assignee"));
        if (assignee == null && UserContext.getUsername() != null) {
            assignee = UserContext.getUsername();
        }
        return Result.ok(taskPoolService.claim(Long.valueOf(String.valueOf(body.get("poolId"))), assignee));
    }

    @PostMapping("/release")
    public Result<Map<String, Object>> release(@RequestBody Map<String, Object> body) {
        String operator = UserContext.getUsername() == null ? str(body.get("operator")) : UserContext.getUsername();
        return Result.ok(taskPoolService.release(Long.valueOf(String.valueOf(body.get("poolId"))), operator));
    }

    @PostMapping("/progress")
    public Result<Map<String, Object>> progress(@RequestBody(required = false) Map<String, Object> body) {
        Long warehouseId = body == null || body.get("warehouseId") == null
                ? null : Long.valueOf(String.valueOf(body.get("warehouseId")));
        return Result.ok(taskPoolService.progress(warehouseId));
    }

    private static String str(Object o) {
        return o == null || String.valueOf(o).isBlank() ? null : String.valueOf(o).trim();
    }
}
