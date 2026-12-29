package com.wms_warehouse.pda.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import com.wms_warehouse.common.entity.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * V3.3 F-03 打印机档案。
 *
 * <p>只记录「谁在哪台机打」所需的最小信息，不存驱动参数：
 * 本版打印仍由浏览器完成，档案的用途是选择、留痕与停用管理。
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("wms_printer")
public class WmsPrinter extends BaseEntity {

    private String printerCode;

    private String printerName;

    private Long warehouseId;

    /** LABEL 标签 / A4 / DOT_MATRIX 针式 */
    private String printerType;

    /** USB / NET / SERIAL */
    private String connectionType;

    private String address;

    /** 1 默认机 / 0 非默认 */
    private Integer isDefault;

    /** 1 启用 / 0 停用 */
    private Integer status;

    private String remark;
}
