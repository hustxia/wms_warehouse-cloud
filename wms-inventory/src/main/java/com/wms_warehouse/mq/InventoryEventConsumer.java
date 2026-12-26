package com.wms_warehouse.mq;

import com.wms_warehouse.common.mq.InventoryEvent;
import com.wms_warehouse.common.mq.MqLedgerService;
import com.wms_warehouse.common.mq.MqProperties;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.client.consumer.listener.MessageListenerConcurrently;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 库存事件消费者（F-01 消费端 + F-03 重试/死信）。
 *
 * <p>失败处理口径：
 * <ul>
 *   <li>业务/数据库异常 → {@code RECONSUME_LATER}，broker 按退避重投；</li>
 *   <li>重投次数达到 {@code app.mq.max-retry} → 落死信表、台账置 DEAD，然后**丢弃消息**
 *       （返回 CONSUME_SUCCESS），避免无限重投拖垮消费队列；</li>
 *   <li>死信可由运维 {@code POST /internal/mq/replay/{eventId}} 重放，重放走同一个
 *       {@link InventoryEventApplier}，幂等键保证不重复扣加。</li>
 * </ul>
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "enabled", havingValue = "true")
public class InventoryEventConsumer {

    private final MqProperties props;

    private final MqLedgerService ledger;

    private final InventoryEventApplier applier;

    private DefaultMQPushConsumer consumer;

    public InventoryEventConsumer(MqProperties props, MqLedgerService ledger, InventoryEventApplier applier) {
        this.props = props;
        this.ledger = ledger;
        this.applier = applier;
    }

    @PostConstruct
    public void start() {
        try {
            consumer = new DefaultMQPushConsumer(props.getConsumerGroup());
            consumer.setNamesrvAddr(props.getNamesrv());
            consumer.setConsumeThreadMin(4);
            consumer.setConsumeThreadMax(16);
            consumer.subscribe(props.getTopic(), "*");
            consumer.registerMessageListener((MessageListenerConcurrently) (msgs, context) -> consume(msgs));
            consumer.start();
            log.info("[MQ] 库存事件消费者已启动 group={} topic={} namesrv={}",
                    props.getConsumerGroup(), props.getTopic(), props.getNamesrv());
        } catch (Exception e) {
            // 启动失败不阻断服务：MQ 可能比库存服务晚就绪，健康检查会报 mq: DOWN
            log.error("[MQ] 库存事件消费者启动失败，稍后依赖健康检查告警：{}", e.getMessage(), e);
        }
    }

    @PreDestroy
    public void stop() {
        if (consumer != null) {
            consumer.shutdown();
            log.info("[MQ] 库存事件消费者已关闭");
        }
    }

    private ConsumeConcurrentlyStatus consume(List<MessageExt> msgs) {
        for (MessageExt msg : msgs) {
            InventoryEvent event = null;
            try {
                event = MqLedgerService.fromJson(new String(msg.getBody(), StandardCharsets.UTF_8));
                // F-04：把生产端的 traceId 接着用到消费链路，日志能串起来
                com.wms_warehouse.common.trace.TraceContext.set(event.getTraceId());
                boolean applied = applier.apply(event);
                ledger.markConsumed(event.getEventId());
                log.info("[MQ] 消费成功 eventId={} applied={} reconsume={}",
                        event.getEventId(), applied, msg.getReconsumeTimes());
            } catch (Exception e) {
                String eventId = event != null ? event.getEventId() : msg.getKeys();
                int retried = msg.getReconsumeTimes();
                log.error("[MQ] 消费失败 eventId={} 第 {} 次：{}", eventId, retried + 1, e.getMessage(), e);
                if (retried + 1 >= props.getMaxRetry()) {
                    ledger.markDead(eventId, e.getMessage(), retried + 1);
                    log.error("[MQ] 重试超限，进死信 eventId={}", eventId);
                    continue;
                }
                ledger.markFailed(eventId, e.getMessage(), retried + 1);
                return ConsumeConcurrentlyStatus.RECONSUME_LATER;
            }
        }
        return ConsumeConcurrentlyStatus.CONSUME_SUCCESS;
    }

    /** 供健康检查判断消费者是否真的起来了 */
    public boolean isRunning() {
        return consumer != null;
    }
}
