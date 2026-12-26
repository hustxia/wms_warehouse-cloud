package com.wms_warehouse.mq;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.dynamic.datasource.annotation.DS;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.api.PickItemRequest;
import com.wms_warehouse.common.mq.InventoryEvent;
import com.wms_warehouse.common.mq.MqConst;
import com.wms_warehouse.entity.WmsMqConsumeLog;
import com.wms_warehouse.mapper.WmsMqConsumeLogMapper;
import com.wms_warehouse.service.InventoryAllocationService;
import com.wms_warehouse.service.InventoryCoreService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 库存事件消费逻辑（F-01 消费端）。
 *
 * <p>三个保证：
 * <ol>
 *   <li><b>幂等</b>：{@code wms_mq_consume_log.event_id} 唯一键 + 同事务，重复投递不会重复扣加；</li>
 *   <li><b>原子</b>：一条消息里的多行在同一个库存库事务里应用，要么全成要么全滚；</li>
 *   <li><b>唯一入口</b>：只调 {@link InventoryCoreService}，不绕过它直接 update 库存表。</li>
 * </ol>
 *
 * <p>{@code @DS("inv")} 让本方法整个事务落在库存库 {@code wms_inventory} 上，
 * 与主库的台账/消息写入互不干扰（跨库一致性由 broker 重投 + 对账兜底）。
 */
@Slf4j
@Service
@DS("inv")
public class InventoryEventApplier {

    private final WmsMqConsumeLogMapper consumeLogMapper;

    private final InventoryCoreService inventoryCoreService;

    private final InventoryAllocationService inventoryAllocationService;

    public InventoryEventApplier(WmsMqConsumeLogMapper consumeLogMapper,
                                 InventoryCoreService inventoryCoreService,
                                 InventoryAllocationService inventoryAllocationService) {
        this.consumeLogMapper = consumeLogMapper;
        this.inventoryCoreService = inventoryCoreService;
        this.inventoryAllocationService = inventoryAllocationService;
    }

    /**
     * 应用一条事件。
     *
     * @return true=本次真的写了库存；false=幂等命中（之前已消费过）
     */
    @Transactional(rollbackFor = Exception.class)
    public boolean apply(InventoryEvent event) {
        Long exists = consumeLogMapper.selectCount(new LambdaQueryWrapper<WmsMqConsumeLog>()
                .eq(WmsMqConsumeLog::getEventId, event.getEventId()));
        if (exists != null && exists > 0) {
            log.info("[MQ] 重复投递，跳过 eventId={}", event.getEventId());
            return false;
        }

        WmsMqConsumeLog logRow = new WmsMqConsumeLog();
        logRow.setEventId(event.getEventId());
        logRow.setEventType(event.getEventType());
        consumeLogMapper.insert(logRow);

        if (MqConst.TYPE_INBOUND_INCREASE.equals(event.getEventType())) {
            applyInboundIncrease(event);
            return true;
        }
        if (MqConst.TYPE_OUTBOUND_PICK.equals(event.getEventType())) {
            applyOutboundPick(event);
            return true;
        }
        throw new IllegalStateException("未支持的事件类型：" + event.getEventType());
    }

    private void applyInboundIncrease(InventoryEvent event) {
        for (InventoryEvent.Line line : event.getLines()) {
            InventoryKey key = new InventoryKey(line.getWarehouseId(), line.getOwnerId(), line.getSkuId(),
                    line.getLocationId(), line.getBatchNo() == null ? "" : line.getBatchNo(),
                    line.productionDateValue(), line.expiryDateValue());
            inventoryCoreService.increaseOnHand(key, line.getQty(), line.getTxnType(),
                    event.getBizKey(), line.getRemark());
        }
        log.info("[MQ] 入库上架事件已落库 eventId={} 单据={} 行数={}",
                event.getEventId(), event.getBizKey(), event.getLines().size());
    }

    /**
     * 出库拣货：直接复用 {@link InventoryAllocationService#pick}（同一段「扣在库 + 释放占用 + 销分配切片」），
     * 不为消息通道另写一套扣减逻辑——两条路径的口径必须逐字一致，否则早晚出现「同步扣 1、消息扣 2」。
     */
    private void applyOutboundPick(InventoryEvent event) {
        for (InventoryEvent.Line line : event.getLines()) {
            PickItemRequest req = new PickItemRequest();
            req.setOrderId(event.getOrderId());
            req.setOrderNo(event.getBizKey());
            req.setItemId(line.getItemId());
            req.setQty(line.getQty());
            inventoryAllocationService.pick(req);
        }
        log.info("[MQ] 出库拣货事件已落库 eventId={} 单据={} 行数={}",
                event.getEventId(), event.getBizKey(), event.getLines().size());
    }
}
