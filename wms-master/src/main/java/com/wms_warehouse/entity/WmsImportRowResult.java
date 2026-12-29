package com.wms_warehouse.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * V3.3 F-04 导入行结果。
 *
 * <p>失败行必须能定位到「第几行、哪个字段、什么原因」——
 * 只说「导入失败 3 行」等于让用户自己去 2000 行里找。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_import_row_result")
public class WmsImportRowResult extends BaseEntity {

    private Long batchId;

    private String batchNo;

    /** Excel 行号（含表头，从 2 开始） */
    private Integer rowNo;

    /** 业务键（编码） */
    private String rowKey;

    /** CREATED/UPDATED/SKIPPED/FAILED */
    private String action;

    /** 说明/错误原因 */
    private String message;
}
