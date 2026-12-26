package com.wms_warehouse.controller;

import com.wms_warehouse.common.mq.MqConst;
import com.wms_warehouse.common.mq.MqLedgerService;
import com.wms_warehouse.common.mq.MqProperties;
import com.wms_warehouse.mq.InventoryEventConsumer;
import com.wms_warehouse.service.InventoryMonitorService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 库存域健康聚合（F-04）。
 *
 * <p>为什么放在库存服务：它同时看得到**库存库**（独立库）和**消息台账**（主库），
 * 一处就能判断「库存服务活着 + 库存库能查 + 消费者接上了 + 有没有积压/死信」。
 * 其它 5 个服务的轻量自检在 {@code /internal/health}（wms-common 统一提供）。
 */
@Tag(name = "健康聚合")
@RestController
@RequestMapping("/actuator")
public class WmsHealthAggregateController {

    private final InventoryMonitorService monitorService;

    private final MqLedgerService ledger;

    private final MqProperties mqProperties;

    private final ObjectProvider<InventoryEventConsumer> consumerProvider;

    public WmsHealthAggregateController(InventoryMonitorService monitorService, MqLedgerService ledger,
                                        MqProperties mqProperties,
                                        ObjectProvider<InventoryEventConsumer> consumerProvider) {
        this.monitorService = monitorService;
        this.ledger = ledger;
        this.mqProperties = mqProperties;
        this.consumerProvider = consumerProvider;
    }

    @Operation(summary = "库存域健康聚合")
    @GetMapping("/wms-health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        Map<String, Object> inventory = monitorService.snapshot();
        boolean dbUp = Boolean.TRUE.equals(inventory.get("dbUp"));

        InventoryEventConsumer consumer = consumerProvider.getIfAvailable();
        boolean consumerUp = consumer != null && consumer.isRunning();

        long sent = ledger.countByStatus(MqConst.STATUS_SENT);
        long failed = ledger.countByStatus(MqConst.STATUS_FAILED);
        long dead = ledger.countByStatus(MqConst.STATUS_DEAD);

        body.put("service", "wms-inventory");
        body.put("time", LocalDateTime.now().toString());
        body.put("inventory", inventory);
        body.put("mq", Map.of(
                "enabled", mqProperties.isEnabled(),
                "namesrv", mqProperties.getNamesrv(),
                "consumerUp", consumerUp,
                "sentBacklog", sent,
                "failed", failed,
                "dead", dead));

        boolean healthy = dbUp && (!mqProperties.isEnabled() || consumerUp);
        body.put("status", healthy ? "UP" : "DEGRADED");
        return body;
    }
}
