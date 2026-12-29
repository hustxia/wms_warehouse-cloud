package com.wms_warehouse.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * V3.3 F-01 开放接口应用凭证（ERP/OMS/TMS）。
 *
 * <p>{@code appSecret} 只用于 HMAC 校验，管理端点返回时必须掩码。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_open_app")
public class WmsOpenApp extends BaseEntity {

    /** 应用编码（签名头 X-Open-App 取值） */
    private String appCode;

    /** 应用名称 */
    private String appName;

    /** 类型：ERP/OMS/TMS */
    private String appType;

    /** 接入 Key */
    private String appKey;

    /** 接入密钥（HMAC-SHA256 签名材料） */
    private String appSecret;

    /** 默认仓库ID：下单未指定仓库时使用 */
    private Long warehouseId;

    /** 回传模式：PULL 拉取 / PUSH 推送 */
    private String callbackMode;

    /** PUSH 回传地址 */
    private String callbackUrl;

    /** 状态：1 启用 / 0 停用 */
    private Integer status;

    /** 备注 */
    private String remark;
}
