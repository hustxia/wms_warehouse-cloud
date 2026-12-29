package com.wms_warehouse.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * V3.3 F-01 外部单号映射。
 *
 * <p>唯一键 {@code (app_code, ext_order_no, doc_type)} 是「重复推送不重复建单」的最后一道闸：
 * 进程内的先查后插挡不住并发，唯一键才挡得住。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_open_order_map")
public class WmsOpenOrderMap extends BaseEntity {

    /** 应用编码 */
    private String appCode;

    /** 外部单号 */
    private String extOrderNo;

    /** 单据类型：OUTBOUND */
    private String docType;

    /** WMS 单据ID */
    private Long wmsDocId;

    /** WMS 单据号 */
    private String wmsDocNo;

    /** 最近一次回传/映射状态 */
    private String extStatus;

    /** 首次推送内容摘要（同单不同内容直接拒绝） */
    private String payloadHash;

    /** 首次推送的幂等键 */
    private String requestId;

    /** 备注 */
    private String remark;
}
