package com.wms_warehouse.common.mq;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 消息台账读写（F-03 的重试/死信/重放都落在这里）。
 *
 * <p>写入时机很关键：
 * <ul>
 *   <li>{@link #recordSent} 必须在**生产端本地事务内**调用，行存在 ⇔ 本地已提交，
 *       broker 回查 {@code checkLocalTransaction} 靠它判 COMMIT/ROLLBACK；</li>
 *   <li>其余状态回写由消费端在库存事务**提交之后**单独调用，失败只影响台账新鲜度，
 *       不影响库存正确性（库存正确性由 wms_mq_consume_log 唯一键 + 同事务保证）。</li>
 * </ul>
 */
@Slf4j
@Service
public class MqLedgerService {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final WmsMqMessageMapper messageMapper;
    private final WmsMqDeadLetterMapper deadLetterMapper;

    public MqLedgerService(WmsMqMessageMapper messageMapper, WmsMqDeadLetterMapper deadLetterMapper) {
        this.messageMapper = messageMapper;
        this.deadLetterMapper = deadLetterMapper;
    }

    /** 生产端本地事务内写入（幂等：同一 eventId 只留首次） */
    public void recordSent(InventoryEvent event) {
        WmsMqMessage row = new WmsMqMessage();
        row.setEventId(event.getEventId());
        row.setEventType(event.getEventType());
        row.setTopic("");
        row.setBizKey(event.getBizKey() == null ? "" : event.getBizKey());
        row.setPayload(toJson(event));
        row.setStatus(MqConst.STATUS_SENT);
        row.setRetryCount(0);
        row.setTraceId(event.getTraceId() == null ? "" : event.getTraceId());
        messageMapper.insert(row);
    }

    public WmsMqMessage find(String eventId) {
        return messageMapper.selectOne(new LambdaQueryWrapper<WmsMqMessage>()
                .eq(WmsMqMessage::getEventId, eventId).last("limit 1"));
    }

    public List<WmsMqMessage> listByStatus(String status, int limit) {
        return messageMapper.selectList(new LambdaQueryWrapper<WmsMqMessage>()
                .eq(status != null && !status.isEmpty(), WmsMqMessage::getStatus, status)
                .orderByDesc(WmsMqMessage::getId)
                .last("limit " + Math.max(1, Math.min(limit, 200))));
    }

    public long countByStatus(String status) {
        return messageMapper.selectCount(new LambdaQueryWrapper<WmsMqMessage>()
                .eq(WmsMqMessage::getStatus, status));
    }

    public void markConsumed(String eventId) {
        updateStatus(eventId, MqConst.STATUS_CONSUMED, null, null);
    }

    public void markFailed(String eventId, String error, int retryCount) {
        updateStatus(eventId, MqConst.STATUS_FAILED, error, retryCount);
    }

    public void markDead(String eventId, String error, int retryCount) {
        updateStatus(eventId, MqConst.STATUS_DEAD, error, retryCount);
        WmsMqMessage row = find(eventId);
        if (row == null) {
            return;
        }
        Long exists = deadLetterMapper.selectCount(new LambdaQueryWrapper<WmsMqDeadLetter>()
                .eq(WmsMqDeadLetter::getEventId, eventId));
        if (exists != null && exists > 0) {
            return;
        }
        WmsMqDeadLetter letter = new WmsMqDeadLetter();
        letter.setEventId(eventId);
        letter.setEventType(row.getEventType());
        letter.setPayload(row.getPayload());
        letter.setErrorMsg(truncate(error));
        letter.setRetryCount(retryCount);
        letter.setReplayed(0);
        deadLetterMapper.insert(letter);
    }

    public void markReplayed(String eventId) {
        WmsMqDeadLetter letter = deadLetterMapper.selectOne(new LambdaQueryWrapper<WmsMqDeadLetter>()
                .eq(WmsMqDeadLetter::getEventId, eventId).last("limit 1"));
        if (letter != null) {
            letter.setReplayed(1);
            deadLetterMapper.updateById(letter);
        }
    }

    public long countDeadLetter() {
        return deadLetterMapper.selectCount(null);
    }

    /**
     * 有界等待消费结果：快路径（库存服务正常）几十毫秒内返回 true，
     * 慢路径（库存服务宕机）等到上限后返回 false，调用方降级为"已受理"。
     */
    public boolean awaitConsumed(String eventId, long waitMs) {
        long deadline = System.currentTimeMillis() + Math.max(0, waitMs);
        do {
            WmsMqMessage row = find(eventId);
            if (row != null) {
                if (MqConst.STATUS_CONSUMED.equals(row.getStatus())) {
                    return true;
                }
                if (MqConst.STATUS_DEAD.equals(row.getStatus())) {
                    return false;
                }
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        } while (System.currentTimeMillis() < deadline);
        return false;
    }

    private void updateStatus(String eventId, String status, String error, Integer retryCount) {
        WmsMqMessage row = find(eventId);
        if (row == null) {
            log.warn("[MQ] 台账不存在，跳过状态回写 eventId={} status={}", eventId, status);
            return;
        }
        row.setStatus(status);
        if (error != null) {
            row.setErrorMsg(truncate(error));
        }
        if (retryCount != null) {
            row.setRetryCount(retryCount);
        }
        messageMapper.updateById(row);
    }

    private static String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() <= 900 ? text : text.substring(0, 900);
    }

    public static String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("事件序列化失败：" + e.getMessage(), e);
        }
    }

    public static InventoryEvent fromJson(String json) {
        try {
            return JSON.readValue(json, InventoryEvent.class);
        } catch (Exception e) {
            throw new IllegalStateException("事件反序列化失败：" + e.getMessage(), e);
        }
    }
}
