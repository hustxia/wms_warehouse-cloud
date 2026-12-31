package com.wms_warehouse.common.api;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;

/**
 * 库存业务键：仓库 + 货主 + SKU + 库位 + 批次，与 {@code wms_inventory} 唯一键 uk_inv 一一对应。
 *
 * <p>放在 wms-common 是因为它是**跨服务契约**：入库服务上架时要按它增加库存，
 * 库存服务按它定位记录。契约放在公共模块，避免两边各写一份字段顺序不一致的副本。
 */
@Data
@NoArgsConstructor
public class InventoryKey {

    private Long warehouseId;

    private Long ownerId;

    private Long skuId;

    private Long locationId;

    /** 非批次管理的 SKU 用空串，不用 null——唯一键里 null 不参与去重 */
    private String batchNo;

    private LocalDate productionDate;

    private LocalDate expiryDate;

    /** V5.4：库存所有权类型 OWNED（默认）/ CONSIGNMENT（寄售，不参与普通可用量） */
    private String ownerType = "OWNED";

    /** 兼容历史 7 参调用：所有权默认 OWNED */
    public InventoryKey(Long warehouseId, Long ownerId, Long skuId, Long locationId,
                        String batchNo, LocalDate productionDate, LocalDate expiryDate) {
        this.warehouseId = warehouseId;
        this.ownerId = ownerId;
        this.skuId = skuId;
        this.locationId = locationId;
        this.batchNo = batchNo;
        this.productionDate = productionDate;
        this.expiryDate = expiryDate;
        this.ownerType = "OWNED";
    }

    public InventoryKey(Long warehouseId, Long ownerId, Long skuId, Long locationId,
                        String batchNo, LocalDate productionDate, LocalDate expiryDate, String ownerType) {
        this(warehouseId, ownerId, skuId, locationId, batchNo, productionDate, expiryDate);
        this.ownerType = ownerType == null || ownerType.isBlank() ? "OWNED" : ownerType;
    }
}
