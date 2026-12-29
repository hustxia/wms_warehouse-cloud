package com.wms_warehouse.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/**
 * V3.3 F-02 状态回传任务。
 *
 * <p>唯一键 {@code (app_code, wms_doc_id, event)}：同一单据同一事件永远只有一条任务，
 * 重复入队直接被数据库拒绝，不靠代码判断。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_open_callback_task")
public class WmsOpenCallbackTask extends BaseEntity {

    /** 应用编码 */
    private String appCode;

    /** 外部单号 */
    private String extOrderNo;

    /** 单据类型 */
    private String docType;

    /** WMS 单据ID */
    private Long wmsDocId;

    /** WMS 单据号 */
    private String wmsDocNo;

    /** 事件（取 WMS 状态）：ALLOCATED/PICKED/SHIPPED/CANCELLED */
    private String event;

    /** 回传载荷（JSON） */
    private String payload;

    /** PENDING 待投递 / SUCCESS 成功 / FAILED 永久失败 */
    private String status;

    /** 已尝试次数 */
    private Integer attempt;

    /** 最大尝试次数 */
    private Integer maxAttempt;

    /** 下次重试时间（退避） */
    private LocalDateTime nextRetryAt;

    /** 最后一次错误 */
    private String lastError;

    /** 最后尝试时间 */
    private LocalDateTime lastAttemptAt;

    /** 投递/拉取确认时间 */
    private LocalDateTime deliveredAt;

    /** 幂等键 */
    private String requestId;
}
