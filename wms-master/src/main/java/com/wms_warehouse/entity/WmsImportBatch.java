package com.wms_warehouse.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * V3.3 F-04 主数据导入批次。
 *
 * <p>唯一键 {@code (file_md5, master_type)}：同一份文件重复提交直接回放首次批次，
 * 既是幂等保护，也避免「手滑点了两次提交」把同一批数据写两遍。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_import_batch")
public class WmsImportBatch extends BaseEntity {

    /** 批次号 */
    private String batchNo;

    /** 主数据类型：SKU/WAREHOUSE/ZONE/LOCATION/OWNER */
    private String masterType;

    /** 文件名 */
    private String fileName;

    /** 文件内容 MD5（32 位小写） */
    private String fileMd5;

    private Integer totalRows;

    private Integer insertedRows;

    private Integer updatedRows;

    private Integer skippedRows;

    private Integer failedRows;

    /** RUNNING/SUCCESS/PARTIAL/FAILED */
    private String status;

    /** 操作人 */
    private String operator;

    private LocalDateTime startedAt;

    private LocalDateTime finishedAt;

    private String remark;
}
