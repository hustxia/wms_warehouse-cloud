package com.wms_warehouse.pda.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** V3.1 PDA 任务池 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_task_pool")
public class WmsTaskPool extends BaseEntity {
    private String poolNo;
    private String taskType;
    private Long taskId;
    private String taskNo;
    private Long orderId;
    private Long warehouseId;
    private Long skuId;
    private Long locationId;
    private String batchNo;
    private BigDecimal taskQty;
    private String status;
    private String assignee;
    private Integer priority;
    private LocalDateTime claimedAt;
    private LocalDateTime finishedAt;
}
