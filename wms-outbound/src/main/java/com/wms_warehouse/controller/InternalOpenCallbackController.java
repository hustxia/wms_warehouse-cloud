package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.OpenCallbackService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V3.3 F-02 回传投递内部端点。
 *
 * <p>定时任务与运维都调这一个端点：默认不在服务里开 @Scheduled，避免无人值守时
 * 对不可达地址反复重试刷日志；需要时由调度系统按分钟触发。
 */
@RestController
public class InternalOpenCallbackController {

    @Autowired
    private OpenCallbackService callbackService;

    @PostMapping("/internal/open/callback/dispatch")
    public Result<Map<String, Object>> dispatch(
            @RequestParam(value = "limit", required = false, defaultValue = "50") int limit) {
        return Result.ok(callbackService.dispatch(limit));
    }

    @PostMapping("/internal/open/callback/retry/{id}")
    public Result<Map<String, Object>> retry(@PathVariable("id") Long id) {
        return Result.ok(callbackService.retry(id));
    }

    @PostMapping("/internal/open/callback/enqueue/{orderId}/{event}")
    public Result<Map<String, Object>> enqueue(@PathVariable("orderId") Long orderId,
                                               @PathVariable("event") String event,
                                               @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(callbackService.enqueueForOrderById(orderId, event));
    }
}
