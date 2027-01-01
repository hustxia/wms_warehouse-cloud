package com.wms_warehouse.vo;

import lombok.Data;
import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.math.BigDecimal;

/**
 * 收货记录表 VO
 */
@Data
public class WmsReceiptRecordVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // <gen:begin key="vo-fields">
    private Long id;
    private Long orderId;
    private Long itemId;
    private Long skuId;
    private String batchNo;
    private BigDecimal receivedQty;
    private Long locationId;
    private Long operatorId;
    private LocalDateTime receivedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    // <gen:end key="vo-fields">
    // ===== 以下为手写区：写在 gen:end 之后的内容，重新生成不会被覆盖 =====
    /** 关联字段名称（列表/详情展示用，避免页面显示裸 id） */
    private String skuName;
    private String locationCode;
    /** 入库单号与入库明细摘要（详情多 tab 展示） */
    private String orderNo;
    private String orderType;
    private String orderStatus;
    private Integer itemLineNo;
    private String itemSkuName;
    private String itemBatchNo;
    private BigDecimal itemExpectedQty;
    private BigDecimal itemReceivedQty;
    private String itemStatus;
}
