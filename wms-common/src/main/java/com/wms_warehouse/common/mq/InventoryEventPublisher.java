package com.wms_warehouse.common.mq;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.apache.rocketmq.client.exception.MQClientException;
import org.apache.rocketmq.client.producer.LocalTransactionState;
import org.apache.rocketmq.client.producer.TransactionListener;
import org.apache.rocketmq.client.producer.TransactionMQProducer;
import org.apache.rocketmq.client.producer.TransactionSendResult;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageExt;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 事务消息发布器（F-01）。
 *
 * <p>顺序是 RocketMQ 事务消息的标准三段式，而不是「本地消息表 + 定时扫表」：
 * <ol>
 *   <li>发半消息（broker 存下但不可见）；</li>
 *   <li>broker 回半消息成功后，在**本线程**回调 {@code executeLocalTransaction}，
 *       里面用 {@link Supplier} 跑生产端本地事务（单据状态 + 台账），成功 COMMIT / 异常 ROLLBACK；</li>
 *   <li>COMMIT 后 broker 才把消息投给库存侧；生产端若中途崩溃，broker 回查
 *       {@code checkLocalTransaction}，用「台账行是否存在」判定——行在 ⇔ 本地已提交。</li>
 * </ol>
 *
 * <p>因此「远程成功、本地失败」不可能再发生：消息只有在本地事务提交后才可见。
 */
@Slf4j
@Component
@ConditionalOnProperty(prefix = "app.mq", name = "enabled", havingValue = "true")
public class InventoryEventPublisher {

    private final MqProperties props;

    private final MqLedgerService ledger;

    private TransactionMQProducer producer;

    public InventoryEventPublisher(MqProperties props, MqLedgerService ledger) {
        this.props = props;
        this.ledger = ledger;
    }

    @PostConstruct
    public void start() {
        try {
            producer = new TransactionMQProducer(props.getProducerGroup());
            producer.setNamesrvAddr(props.getNamesrv());
            producer.setSendMsgTimeout(5000);
            producer.setRetryTimesWhenSendFailed(2);
            producer.setTransactionListener(new Listener());
            producer.start();
            log.info("[MQ] 事务消息生产者已启动 group={} namesrv={} topic={}",
                    props.getProducerGroup(), props.getNamesrv(), props.getTopic());
        } catch (MQClientException e) {
            throw new IllegalStateException("事务消息生产者启动失败：" + e.getErrorMessage(), e);
        }
    }

    @PreDestroy
    public void stop() {
        if (producer != null) {
            producer.shutdown();
            log.info("[MQ] 事务消息生产者已关闭");
        }
    }

    /**
     * 发事务消息并执行本地事务。
     *
     * @param event   事件体（eventId 必须已生成）
     * @param localTx 生产端本地事务（内部请用 TransactionTemplate 包，且要把 ledger.recordSent 放进去）
     * @return 本地事务返回值 + 是否提交
     */
    public PublishOutcome publish(InventoryEvent event, Supplier<Map<String, Object>> localTx) {
        LocalArg arg = new LocalArg(localTx);
        TransactionSendResult sendResult;
        try {
            Message msg = new Message(props.getTopic(), event.getEventType(), event.getEventId(),
                    MqLedgerService.toJson(event).getBytes(StandardCharsets.UTF_8));
            msg.setKeys(event.getEventId());
            sendResult = producer.sendMessageInTransaction(msg, arg);
        } catch (MQClientException e) {
            throw new IllegalStateException("事务消息发送失败：" + e.getErrorMessage(), e);
        }
        if (arg.error != null) {
            // 本地事务失败：原样抛给调用方（业务异常保留原类型与错误码）
            if (arg.error instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(arg.error.getMessage(), arg.error);
        }
        if (sendResult.getLocalTransactionState() != LocalTransactionState.COMMIT_MESSAGE) {
            throw new IllegalStateException("事务消息本地事务未提交：" + sendResult.getLocalTransactionState());
        }
        return new PublishOutcome(arg.result, true);
    }

    /** 有界等待库存侧消费结果，超时返回 false（降级为最终一致，不抛错） */
    public boolean awaitConsumed(String eventId) {
        return ledger.awaitConsumed(eventId, props.getWaitMs());
    }

    private class Listener implements TransactionListener {

        @Override
        public LocalTransactionState executeLocalTransaction(Message msg, Object arg) {
            LocalArg local = (LocalArg) arg;
            try {
                local.result = local.localTx.get();
                return LocalTransactionState.COMMIT_MESSAGE;
            } catch (Throwable t) {
                local.error = t;
                log.warn("[MQ] 本地事务失败，回滚半消息 eventId={} err={}", msg.getKeys(), t.getMessage());
                return LocalTransactionState.ROLLBACK_MESSAGE;
            }
        }

        @Override
        public LocalTransactionState checkLocalTransaction(MessageExt msg) {
            String eventId = msg.getKeys();
            boolean committed = ledger.find(eventId) != null;
            log.info("[MQ] 事务回查 eventId={} -> {}", eventId,
                    committed ? "COMMIT" : "ROLLBACK");
            return committed ? LocalTransactionState.COMMIT_MESSAGE : LocalTransactionState.ROLLBACK_MESSAGE;
        }
    }

    private static class LocalArg {

        private final Supplier<Map<String, Object>> localTx;

        private Map<String, Object> result;

        private Throwable error;

        private LocalArg(Supplier<Map<String, Object>> localTx) {
            this.localTx = localTx;
        }
    }

    /** 发布结果 */
    @Getter
    public static class PublishOutcome {

        private final Map<String, Object> localResult;

        private final boolean committed;

        public PublishOutcome(Map<String, Object> localResult, boolean committed) {
            this.localResult = localResult;
            this.committed = committed;
        }
    }
}
