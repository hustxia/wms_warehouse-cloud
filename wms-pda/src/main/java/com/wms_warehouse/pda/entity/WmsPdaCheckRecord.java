package com.wms_warehouse.pda.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** V3.1 PDA 复核记录 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_pda_check_record")
public class WmsPdaCheckRecord extends BaseEntity {
    private String checkNo;
    private Long orderId;
    private String orderNo;
    private String checker;
    private String requestId;
    private BigDecimal checkedQty;
    private String status;
    private String detailJson;
    private LocalDateTime checkedAt;
}
