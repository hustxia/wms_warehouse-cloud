package com.wms_warehouse.pda.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** V3.1 条码规则 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_barcode_rule")
public class WmsBarcodeRule extends BaseEntity {
    private String ruleCode;
    private String ruleName;
    private String docType;
    private String prefix;
    private Integer seqLen;
    private String barcodeType;
    private String checkDigit;
    private Integer includeDate;
    private String dateFormat;
    private Long currentSeq;
    private Integer status;
    private String remark;
}
