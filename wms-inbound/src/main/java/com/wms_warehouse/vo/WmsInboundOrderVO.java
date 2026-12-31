package com.wms_warehouse.vo;

import lombok.Data;
import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;
import java.time.LocalDate;

/**
 * 入库单主表 VO
 */
@Data
public class WmsInboundOrderVO implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    // <gen:begin key="vo-fields">
    private Long id;
    private String orderNo;
    private String orderType;
    private Long warehouseId;
    private Long ownerId;
    private Long supplierId;
    private String refNo;
    private String status;
    private LocalDate expectedDate;
    private Long operatorId;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private LocalDateTime createTime;
    private LocalDateTime updateTime;
    // <gen:end key="vo-fields">
    // ===== 以下为手写区：写在 gen:end 之后的内容，重新生成不会被覆盖 =====
    /** 关联字段名称（列表/详情展示用，避免页面显示裸 id） */
    private String warehouseName;
    private String ownerName;
    private String supplierName;
}
