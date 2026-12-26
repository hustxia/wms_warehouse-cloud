package com.wms_warehouse.controller;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.mq.InventoryEvent;
import com.wms_warehouse.common.mq.MqConst;
import com.wms_warehouse.common.mq.MqLedgerService;
import com.wms_warehouse.common.mq.WmsMqMessage;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.ResultCode;
import com.wms_warehouse.mq.InventoryEventApplier;
import com.wms_warehouse.service.InventoryMonitorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维接口（F-03 台账/重放、F-04 指标）。仅内网可达，网关不路由 {@code /internal/**}。
 *
 * <p>重放复用消费端同一段逻辑（{@link InventoryEventApplier}），靠 eventId 幂等：
 * 已消费成功的事件重放不会产生任何库存变动。
 */
@Tag(name = "消息与监控内部接口")
@RestController
@RequestMapping("/internal")
public class InternalOpsController {

    private static final String TOKEN_HEADER = "X-Internal-Token";

    @Value("${app.internal.token}")
    private String internalToken;

    private final MqLedgerService ledger;

    private final InventoryEventApplier applier;

    private final InventoryMonitorService monitorService;

    public InternalOpsController(MqLedgerService ledger, InventoryEventApplier applier,
                                 InventoryMonitorService monitorService) {
        this.ledger = ledger;
        this.applier = applier;
        this.monitorService = monitorService;
    }

    @Operation(summary = "消息台账列表")
    @GetMapping("/mq/messages")
    public Result<List<WmsMqMessage>> messages(
            @RequestHeader(value = TOKEN_HEADER, required = false) String token,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "limit", required = false, defaultValue = "50") int limit) {
        checkToken(token);
        return Result.ok(ledger.listByStatus(status, limit));
    }

    @Operation(summary = "重放一条消息（幂等）")
    @PostMapping("/mq/replay/{eventId}")
    public Result<Map<String, Object>> replay(
            @RequestHeader(value = TOKEN_HEADER, required = false) String token,
            @PathVariable("eventId") String eventId) {
        checkToken(token);
        WmsMqMessage row = ledger.find(eventId);
        if (row == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "消息不存在：" + eventId);
        }
        if (MqConst.STATUS_CONSUMED.equals(row.getStatus())) {
            Map<String, Object> skipped = new LinkedHashMap<>();
            skipped.put("eventId", eventId);
            skipped.put("replayed", false);
            skipped.put("reason", "已消费成功，无需重放");
            return Result.ok(skipped);
        }
        if (!StringUtils.hasText(row.getPayload())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "消息体为空，无法重放：" + eventId);
        }
        InventoryEvent event = MqLedgerService.fromJson(row.getPayload());
        boolean applied = applier.apply(event);
        ledger.markReplayed(eventId);
        ledger.markConsumed(eventId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("eventId", eventId);
        result.put("replayed", true);
        result.put("applied", applied);
        return Result.ok(result);
    }

    @Operation(summary = "消息与库存一致性指标")
    @GetMapping("/monitor/metrics")
    public Result<Map<String, Object>> metrics(
            @RequestHeader(value = TOKEN_HEADER, required = false) String token) {
        checkToken(token);
        Map<String, Object> result = new LinkedHashMap<>(monitorService.snapshot());
        result.put("msgSent", ledger.countByStatus(MqConst.STATUS_SENT));
        result.put("msgFailed", ledger.countByStatus(MqConst.STATUS_FAILED));
        result.put("msgDead", ledger.countByStatus(MqConst.STATUS_DEAD));
        result.put("msgConsumed", ledger.countByStatus(MqConst.STATUS_CONSUMED));
        result.put("deadLetterRows", ledger.countDeadLetter());
        return Result.ok(result);
    }

    private void checkToken(String token) {
        if (!StringUtils.hasText(token) || !token.equals(internalToken)) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "内部调用令牌无效");
        }
    }
}
