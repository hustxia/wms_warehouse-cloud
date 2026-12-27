package com.wms_warehouse.pda.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** V3.1 标签模板 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_label_template")
public class WmsLabelTemplate extends BaseEntity {
    private String templateCode;
    private String templateName;
    private String docType;
    private Integer widthMm;
    private Integer heightMm;
    private String content;
    private String fieldSpec;
    private Integer status;
}
