package com.wms_warehouse.common.mq;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 死信（重试超限）。运维通过 /internal/mq/replay/{eventId} 重放。
 */
@Data
@TableName("wms_mq_dead_letter")
public class WmsMqDeadLetter {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;

    private String eventType;

    private String payload;

    private String errorMsg;

    private Integer retryCount;

    private Integer replayed;

    private LocalDateTime createTime;
}
