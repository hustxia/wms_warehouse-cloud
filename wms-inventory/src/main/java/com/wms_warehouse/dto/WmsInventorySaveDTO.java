package com.wms_warehouse.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalDate;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 库存表保存 DTO（新增/修改）
 */
@Data
public class WmsInventorySaveDTO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // <gen:begin key="dto-fields">
    /**
     * 主键，新增时为空
     */
    private Long id;

    @NotNull(message = "仓库ID不能为空")
    private Long warehouseId;
    @NotNull(message = "货主ID不能为空")
    private Long ownerId;
    @NotNull(message = "SKU ID不能为空")
    private Long skuId;
    @NotNull(message = "库位ID不能为空")
    private Long locationId;
    @NotBlank(message = "批次号不能为空") @Size(max = 64, message = "批次号长度不能超过64")
    private String batchNo;
    private LocalDate productionDate;
    private LocalDate expiryDate;
    @NotNull(message = "在库数量不能为空")
    private BigDecimal qtyOnHand;
    @NotNull(message = "已分配数量不能为空")
    private BigDecimal qtyAllocated;
    @NotNull(message = "锁定数量不能为空")
    private BigDecimal qtyLocked;
    private BigDecimal qtyAvailable;
    @NotNull(message = "乐观锁版本号不能为空")
    private Integer version;
    @NotNull(message = "更新时间不能为空")
    private LocalDateTime updatedAt;
    // <gen:end key="dto-fields">
    // ===== 以下为手写区：写在 gen:end 之后的内容，重新生成不会被覆盖 =====
}
