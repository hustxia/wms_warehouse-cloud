package com.wms_warehouse.common.mq;

/**
 * 消息常量：事件类型与台账状态。
 */
public final class MqConst {

    private MqConst() {
    }

    /** 入库上架增在库量 */
    public static final String TYPE_INBOUND_INCREASE = "INBOUND_INCREASE";

    /** 出库拣货减在库量（V2.0 事务消息：直接拣货与波次任务确认共用，消费端走 InventoryAllocationService.pick） */
    public static final String TYPE_OUTBOUND_PICK = "OUTBOUND_PICK";

    /** 台账：本地事务已提交，等待消费 */
    public static final String STATUS_SENT = "SENT";

    /** 台账：库存侧已消费成功 */
    public static final String STATUS_CONSUMED = "CONSUMED";

    /** 台账：消费失败（还会被 broker 重投） */
    public static final String STATUS_FAILED = "FAILED";

    /** 台账：重试超限，进死信 */
    public static final String STATUS_DEAD = "DEAD";
}
