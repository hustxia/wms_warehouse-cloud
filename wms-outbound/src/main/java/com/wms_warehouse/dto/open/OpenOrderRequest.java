package com.wms_warehouse.dto.open;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.math.BigDecimal;
import java.util.List;

/** V3.3 F-01 开放接口下单请求体（外部系统 → WMS）。 */
@Data
public class OpenOrderRequest {

    /** 外部单号（ERP/OMS 销售单号），同一应用内唯一 */
    @NotBlank(message = "extOrderNo 不能为空")
    private String extOrderNo;

    /** 仓库ID，不传取应用默认仓库 */
    private Long warehouseId;

    private Long ownerId;

    private Long customerId;

    /** 类型：SALES/RETURN_TO_SUPPLIER/TRANSFER_OUT，默认 SALES */
    private String orderType;

    /** 优先级 1~9，默认 5 */
    private Integer priority;

    private String carrier;

    private String remark;

    /** 幂等键：同一 requestId 重复推送直接回放首次结果 */
    @NotBlank(message = "requestId 不能为空")
    private String requestId;

    @Valid
    @NotEmpty(message = "明细不能为空")
    private List<Item> items;

    @Data
    public static class Item {

        /** SKU 编码（推荐） */
        private String skuCode;

        /** SKU ID（与 skuCode 二选一） */
        private Long skuId;

        @NotNull(message = "数量不能为空")
        private BigDecimal qty;
    }
}
