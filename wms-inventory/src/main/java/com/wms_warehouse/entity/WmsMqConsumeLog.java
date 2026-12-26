package com.wms_warehouse.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 消费幂等表（库存库 wms_mq_consume_log）。
 *
 * <p>它必须和库存写入在**同一个事务**里：先插幂等键再改库存，
 * 消息被重复投递时唯一键冲突（或先查已存在）直接空转，库存不会被扣两次。
 */
@Data
@TableName("wms_mq_consume_log")
public class WmsMqConsumeLog {

    @TableId(type = IdType.AUTO)
    private Long id;

    private String eventId;

    private String eventType;

    private String resultJson;

    private LocalDateTime consumedAt;
}
