package com.wms_warehouse.dto.biz;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** V1.2 波次生成请求：按仓库（可加承运商）合并已分配出库单。 */
@Data
public class GenerateWaveRequest {

    @NotNull(message = "warehouseId 不能为空")
    private Long warehouseId;

    /** 可选：按承运商进一步筛选已分配出库单 */
    private String carrier;

    private String waveType;

    @NotBlank(message = "requestId 不能为空")
    private String requestId;

    /** V5.3 M11-1：模板最大合并单数（可选；null 表示不限） */
    private Integer maxOrders;
}
