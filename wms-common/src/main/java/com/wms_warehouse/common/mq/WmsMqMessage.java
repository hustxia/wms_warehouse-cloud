package com.wms_warehouse.common.mq;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 事务消息台账（主库 wms_mq_message）。
 *
 * <p>只做**监控 / 重放 / 排障**，不是投递主路径：投递靠 broker 半消息 + 回查。
 * 行存在即代表「生产端本地事务已提交」——{@code checkLocalTransaction} 正是用它回查，
 * 所以这张表的写入必须与业务本地事务同一个事务。
 */
@Data
@TableName("wms_mq_message")
public class WmsMqMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;

    private String eventType;

    private String topic;

    private String bizKey;

    private String payload;

    private String status;

    private Integer retryCount;

    private String errorMsg;

    private String traceId;

    private LocalDateTime createTime;

    private LocalDateTime updateTime;
}
