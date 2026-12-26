package com.wms_warehouse.common.mq;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 库存事件体（事务消息载荷，跨服务契约）。
 *
 * <p>一条消息 = 一次业务动作的全部库存变动行，库存侧在**同一个本地事务**里全部应用，
 * 保证"部分成功"不会出现。
 */
@Data
public class InventoryEvent implements Serializable {

    /** 事件唯一号，生产端生成；库存侧靠它做消费幂等 */
    private String eventId;

    /** 事件类型，见 {@link MqConst} */
    private String eventType;

    /** 单据号，写进流水 ref_order_no */
    private String bizKey;

    /** 单据主键 */
    private Long orderId;

    /** 链路 ID（F-04 透传） */
    private String traceId;

    /** 发生时间（毫秒） */
    private long occurredAt;

    /** 变动行 */
    private List<Line> lines = new ArrayList<>();

    @Data
    public static class Line {

        /** 明细行主键（出库拣货按明细定位） */
        private Long itemId;

        private BigDecimal qty;

        /** 流水类型：PUTAWAY / PICK / ADJUST ... */
        private String txnType;

        private String remark;

        // ---- 以下是 INBOUND_INCREASE 定位库存记录的业务键 ----
        private Long warehouseId;

        private Long ownerId;

        private Long skuId;

        private Long locationId;

        private String batchNo;

        private String productionDate;

        private String expiryDate;

        public LocalDate productionDateValue() {
            return productionDate == null || productionDate.isEmpty() ? null : LocalDate.parse(productionDate);
        }

        public LocalDate expiryDateValue() {
            return expiryDate == null || expiryDate.isEmpty() ? null : LocalDate.parse(expiryDate);
        }
    }
}
