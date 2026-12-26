package com.wms_warehouse.common.mq;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 事务消息配置（V2.0 F-01）。
 *
 * <p>{@code app.mq.enabled=false} 时所有 MQ 组件都不装配，业务回到 V1.x 的 Feign 同步路径，
 * 便于在没有 broker 的机器上做纯业务回归。
 */
@Data
@Component
@ConfigurationProperties(prefix = "app.mq")
public class MqProperties {

    /** 是否启用事务消息（默认关，服务 yml 里显式打开） */
    private boolean enabled = false;

    /** NameServer 地址，多个用分号分隔 */
    private String namesrv = "127.0.0.1:9876";

    /** 库存事件主题 */
    private String topic = "WMS_INVENTORY_EVENT";

    /** 生产组（各服务不同，避免消费位点互相影响） */
    private String producerGroup = "wms-mq-producer";

    /** 库存侧消费组 */
    private String consumerGroup = "wms-inventory-event-consumer";

    /** 生产端等待消费结果的上限（毫秒）；超时降级为最终一致 */
    private long waitMs = 3000;

    /** 消费最大重试次数，超限进死信 */
    private int maxRetry = 16;

    /** 消息体最大堆积校验阈值（F-04 监控用） */
    private long backlogWarn = 100;
}
