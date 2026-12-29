package com.wms_warehouse.pda.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * V3.3 F-03 打印任务。
 *
 * <p>把「渲染结果」落库而不是每次现算：一是打印留痕需要能回看当时打的是什么，
 * 二是单据后续变更后，重打历史任务必须还原成当初的内容。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_print_job")
public class WmsPrintJob extends BaseEntity {

    private String jobNo;

    /** OUTBOUND/INBOUND/PACKAGE/SHIPMENT */
    private String docType;

    private Long docId;

    private String docNo;

    private String templateCode;

    private String printerCode;

    private Integer copies;

    private String renderedHtml;

    /** PENDING/PRINTED/FAILED */
    private String status;

    private String failReason;

    private String requestId;

    private LocalDateTime printedAt;

    private String printedBy;
}
