package com.wms_warehouse.pda.controller;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.service.PdaOperationService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * V4.0 F-03：PDA 离线队列批量补传。
 *
 * <p>复用 V3.1 五类扫码作业的 {@code requestId} 幂等机制：断网期间扫码缓存的重复 requestId
 * 命中 {@code wms_request_log} 直接回放首次结果，不重复写流水、不重复扣减库存；
 * 单条业务失败记入 failed 列表供终端待处理队列重试，不静默丢弃。
 */
@RestController
public class V40OfflineSyncController {

    @Autowired
    private PdaOperationService operationService;

    @Autowired
    private WmsIdempotentService idempotentService;

    @PostMapping("/pda/v4/offline/sync")
    public Result<Map<String, Object>> sync(@RequestBody Map<String, Object> body) {
        Object raw = body.get("actions");
        if (!(raw instanceof List<?> actions) || actions.isEmpty()) {
            throw new BusinessException(400, "actions 不能为空");
        }
        Map<String, Function<Map<String, Object>, Map<String, Object>>> handlers = Map.of(
                "RECEIVE", operationService::receive,
                "PUTAWAY", operationService::putaway,
                "PICK", operationService::pick,
                "CHECK", operationService::check,
                "SHIP", operationService::ship);
        int succeeded = 0, replayed = 0, failed = 0;
        List<Map<String, Object>> results = new ArrayList<>();
        for (Object o : actions) {
            if (!(o instanceof Map<?, ?> rawMap)) {
                failed++;
                results.add(Map.of("status", "FAILED", "error", "动作格式非法"));
                continue;
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> action = (Map<String, Object>) rawMap;
            String type = action.get("action") == null ? "" : String.valueOf(action.get("action")).toUpperCase();
            String requestId = action.get("requestId") == null ? "" : String.valueOf(action.get("requestId"));
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("action", type);
            entry.put("requestId", requestId);
            try {
                Function<Map<String, Object>, Map<String, Object>> handler = handlers.get(type);
                if (handler == null || requestId.isBlank()) {
                    throw new BusinessException(400, "未知作业类型或缺少 requestId：" + type);
                }
                Map<String, Object> replay = idempotentService.findFinished(requestId);
                Map<String, Object> data = replay != null ? replay : handler.apply(action);
                boolean isReplay = replay != null || Boolean.TRUE.equals(data.get("replayed"));
                entry.put("status", isReplay ? "REPLAYED" : "SUCCESS");
                entry.put("data", data);
                if (isReplay) replayed++; else succeeded++;
            } catch (Exception e) {
                entry.put("status", "FAILED");
                entry.put("error", e.getMessage() == null ? "未知错误" : e.getMessage());
                failed++;
            }
            results.add(entry);
        }
        return Result.ok(Map.of("total", actions.size(), "succeeded", succeeded,
                "replayed", replayed, "failed", failed, "results", results));
    }
}
