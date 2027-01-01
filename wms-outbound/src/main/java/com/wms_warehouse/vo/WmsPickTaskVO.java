package com.wms_warehouse.vo;

import lombok.Data;
import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.math.BigDecimal;

/**
 * 拣货任务表 VO
 */
@Data
public class WmsPickTaskVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // <gen:begin key="vo-fields">
    private Long id;
    private String taskNo;
    private Long orderId;
    private Long itemId;
    private Long allocationId;
    private Long skuId;
    private Long locationId;
    private String batchNo;
    private BigDecimal taskQty;
    private BigDecimal pickedQty;
    private String waveNo;
    private String status;
    private Long assigneeId;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    // <gen:end key="vo-fields">
    // ===== 以下为手写区：写在 gen:end 之后的内容，重新生成不会被覆盖 =====
    /** 关联字段名称（列表/详情展示用，避免页面显示裸 id） */
    private String skuName;
    private String locationCode;
    private String assigneeName;
    /** 关联出库单 / 出库明细摘要（详情多 tab 展示） */
    private String orderNo;
    private String orderStatus;
    private Integer itemLineNo;
    private String itemSkuName;
    private String itemBatchNo;
    private java.math.BigDecimal itemOrderQty;
}
