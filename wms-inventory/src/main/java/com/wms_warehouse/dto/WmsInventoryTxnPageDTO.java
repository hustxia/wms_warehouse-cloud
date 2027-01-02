package com.wms_warehouse.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import com.wms_warehouse.common.page.PageQuery;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 库存事务流水表分页查询 DTO
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class WmsInventoryTxnPageDTO extends PageQuery {

    // <gen:begin key="dto-fields">
    // <gen:end key="dto-fields">
    // ===== 以下为手写区：写在 gen:end 之后的内容，重新生成不会被覆盖 =====

    /** V8.1：可选过滤——关联单据号（精确匹配，如入库单号/出库单号）；不传则不过滤，保持原有语义 */
    private String refOrderNo;

    /** V8.1：可选过滤——作业类型（精确匹配，如 RECEIPT/PUTAWAY/PICK/SHIP）；不传则不过滤 */
    private String txnType;
}
