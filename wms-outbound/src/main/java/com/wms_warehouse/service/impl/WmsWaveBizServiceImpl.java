package com.wms_warehouse.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wms_warehouse.client.InventoryClient;
import com.wms_warehouse.common.api.AllocationSlice;
import com.wms_warehouse.common.api.PickItemRequest;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.mq.InventoryEvent;
import com.wms_warehouse.common.mq.InventoryEventPublisher;
import com.wms_warehouse.common.mq.MqConst;
import com.wms_warehouse.common.mq.MqLedgerService;
import com.wms_warehouse.common.mq.MqProperties;
import com.wms_warehouse.common.trace.TraceContext;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.statemachine.DocStateMachine;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.dto.biz.GenerateWaveRequest;
import com.wms_warehouse.entity.WmsOutboundOrder;
import com.wms_warehouse.entity.WmsOutboundOrderItem;
import com.wms_warehouse.entity.WmsPickTask;
import com.wms_warehouse.entity.WmsWave;
import com.wms_warehouse.service.WmsOutboundOrderItemService;
import com.wms_warehouse.service.WmsOutboundOrderService;
import com.wms_warehouse.service.WmsPickTaskService;
import com.wms_warehouse.service.WmsWaveBizService;
import com.wms_warehouse.service.WmsWaveService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 波次合并与拣货任务确认实现（V1.2 F-02）。 */
@Slf4j
@Service
public class WmsWaveBizServiceImpl implements WmsWaveBizService {

    private static final String ACTION_WAVE = "WAVE_GENERATE";
    private static final String ACTION_TASK = "PICK_TASK_CONFIRM";

    @Autowired
    private WmsWaveService waveService;

    @Autowired
    private WmsPickTaskService pickTaskService;

    @Autowired
    private WmsOutboundOrderService outboundOrderService;

    @Autowired
    private WmsOutboundOrderItemService outboundOrderItemService;

    @Autowired
    private InventoryClient inventoryClient;

    @Autowired
    private WmsIdempotentService idempotentService;

    @Autowired
    private MqProperties mqProperties;

    @Autowired
    private MqLedgerService mqLedgerService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    /** MQ 关闭时 publisher 不存在，必须用 ObjectProvider 取，不能直接 @Autowired */
    @Autowired
    private ObjectProvider<InventoryEventPublisher> eventPublisherProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> generate(GenerateWaveRequest request) {
        Map<String, Object> replay = idempotentService.beginOrReplay(
                request.getRequestId(), ACTION_WAVE, String.valueOf(request.getWarehouseId()));
        if (replay != null) {
            return replay;
        }

        LambdaQueryWrapper<WmsOutboundOrder> q = new LambdaQueryWrapper<WmsOutboundOrder>()
                .eq(WmsOutboundOrder::getWarehouseId, request.getWarehouseId())
                .eq(WmsOutboundOrder::getStatus, "ALLOCATED");
        if (StringUtils.hasText(request.getCarrier())) {
            q.eq(WmsOutboundOrder::getCarrier, request.getCarrier());
        }
        List<WmsOutboundOrder> orders = outboundOrderService.list(q.orderByAsc(WmsOutboundOrder::getOrderNo));
        if (orders.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "所选范围内没有「已分配」的出库单可合并波次");
        }
        // V5.3 M11-1：波次模板的最大合并单数上限（按单号升序取前 N 张；未传则不限）
        if (request.getMaxOrders() != null && request.getMaxOrders() > 0 && orders.size() > request.getMaxOrders()) {
            orders = new ArrayList<>(orders.subList(0, request.getMaxOrders()));
        }

        WmsWave wave = new WmsWave();
        wave.setWaveNo(QtyUtils.nextNo("WV"));
        wave.setWarehouseId(request.getWarehouseId());
        wave.setWaveType(StringUtils.hasText(request.getWaveType()) ? request.getWaveType()
                : (StringUtils.hasText(request.getCarrier()) ? "按承运商" : "按订单"));
        wave.setOrderCount(orders.size());
        wave.setStatus("CREATED");
        wave.setCreatedAt(LocalDateTime.now());
        DocStateMachine.move(DocStateMachine.WAVE, "CREATED", "RELEASED");
        wave.setStatus("RELEASED");
        waveService.save(wave);

        int taskCount = 0;
        for (WmsOutboundOrder order : orders) {
            List<AllocationSlice> slices = inventoryClient.allocationsByOrderOrThrow(order.getId());
            if (slices.isEmpty()) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "出库单 " + order.getOrderNo() + " 无有效分配切片，无法生成拣货任务");
            }
            Map<Long, WmsOutboundOrderItem> items = outboundOrderItemService.list(
                    new LambdaQueryWrapper<WmsOutboundOrderItem>()
                            .eq(WmsOutboundOrderItem::getOrderId, order.getId()))
                    .stream().collect(java.util.stream.Collectors.toMap(WmsOutboundOrderItem::getId,
                            i -> i, (a, b) -> a, LinkedHashMap::new));
            for (AllocationSlice slice : slices) {
                WmsOutboundOrderItem item = items.get(slice.getItemId());
                if (item == null) {
                    throw new BusinessException(BizCode.BIZ_FAIL,
                            "出库单 " + order.getOrderNo() + " 的分配切片 " + slice.getAllocationId()
                                    + " 找不到对应明细行，无法生成拣货任务");
                }
                WmsPickTask task = new WmsPickTask();
                task.setTaskNo(QtyUtils.nextNo("PK"));
                task.setOrderId(order.getId());
                task.setItemId(item.getId());
                task.setAllocationId(slice.getAllocationId());
                task.setSkuId(item.getSkuId());
                task.setLocationId(slice.getLocationId());
                task.setBatchNo(slice.getBatchNo() == null ? "" : slice.getBatchNo());
                task.setTaskQty(slice.getQty());
                task.setPickedQty(BigDecimal.ZERO);
                task.setWaveNo(wave.getWaveNo());
                task.setStatus("PENDING");
                task.setCreatedAt(LocalDateTime.now());
                pickTaskService.save(task);
                taskCount++;
            }
            DocStateMachine.move(DocStateMachine.OUTBOUND, order.getStatus(), "PICKING");
            order.setStatus("PICKING");
            outboundOrderService.updateById(order);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("waveNo", wave.getWaveNo());
        result.put("waveId", String.valueOf(wave.getId()));
        result.put("orderCount", orders.size());
        result.put("taskCount", taskCount);
        idempotentService.finish(request.getRequestId(), result);
        return result;
    }

    @Override
    public Map<String, Object> confirmTask(Long taskId, String requestId) {
        InventoryEventPublisher publisher = eventPublisherProvider.getIfAvailable();
        if (!mqProperties.isEnabled() || publisher == null) {
            log.info("[F-01] MQ 未启用，任务确认回落 Feign 同步路径 taskId={}", taskId);
            return transactionTemplate.execute(status -> doConfirmTask(taskId, requestId, null));
        }
        // 重复请求在发半消息之前挡住，避免新 eventId 再扣一遍库存
        Map<String, Object> replay = idempotentService.findFinished(requestId);
        if (replay != null) {
            return replay;
        }
        WmsPickTask task = pickTaskService.getById(taskId);
        if (task == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "拣货任务不存在：" + taskId);
        }
        WmsOutboundOrder order = outboundOrderService.getById(task.getOrderId());
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "关联出库单不存在");
        }
        BigDecimal qty = QtyUtils.requirePositive(task.getTaskQty(), "任务数量");

        InventoryEvent event = new InventoryEvent();
        event.setEventId(UUID.randomUUID().toString().replace("-", ""));
        event.setEventType(MqConst.TYPE_OUTBOUND_PICK);
        event.setBizKey(order.getOrderNo());
        event.setOrderId(order.getId());
        event.setTraceId(TraceContext.getOrNew());
        event.setOccurredAt(System.currentTimeMillis());
        InventoryEvent.Line line = new InventoryEvent.Line();
        line.setItemId(task.getItemId());
        line.setQty(qty);
        line.setTxnType("PICK");
        line.setRemark("波次拣货任务 " + task.getTaskNo());
        event.getLines().add(line);

        InventoryEventPublisher.PublishOutcome outcome = publisher.publish(event,
                () -> transactionTemplate.execute(status -> doConfirmTask(taskId, requestId, event)));
        Map<String, Object> result = outcome.getLocalResult();
        boolean synced = publisher.awaitConsumed(event.getEventId());
        result.put("inventorySync", synced);
        if (!synced) {
            log.warn("[F-01] 库存侧未在等待窗口内确认，降级为最终一致 eventId={} 任务={}",
                    event.getEventId(), task.getTaskNo());
        }
        return result;
    }

    /**
     * 任务确认本地事务体：任务/明细/出库单/波次状态 + 消息台账。
     * {@code event == null} 为 Feign 同步回落路径（自己调库存扣减）；否则扣减交给消费端。
     */
    private Map<String, Object> doConfirmTask(Long taskId, String requestId, InventoryEvent event) {
        WmsPickTask task = pickTaskService.getById(taskId);
        if (task == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "拣货任务不存在：" + taskId);
        }
        Map<String, Object> replay = idempotentService.beginOrReplay(requestId, ACTION_TASK, task.getTaskNo());
        if (replay != null) {
            return replay;
        }
        DocStateMachine.require(DocStateMachine.PICK_TASK, task.getStatus(), "确认拣货",
                "PENDING", "ASSIGNED", "DOING");
        WmsOutboundOrder order = outboundOrderService.getById(task.getOrderId());
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "关联出库单不存在");
        }
        BigDecimal qty = QtyUtils.requirePositive(task.getTaskQty(), "任务数量");
        if (event == null) {
            PickItemRequest pick = new PickItemRequest();
            pick.setOrderId(order.getId());
            pick.setOrderNo(order.getOrderNo());
            pick.setItemId(task.getItemId());
            pick.setQty(qty);
            // 经库存中心唯一入口扣在库 + 释放占用
            inventoryClient.pickItemOrThrow(pick);
        }

        DocStateMachine.move(DocStateMachine.PICK_TASK, task.getStatus(), "DONE");
        task.setPickedQty(qty);
        task.setStatus("DONE");
        task.setAssigneeId(UserContext.getUserId());
        task.setFinishedAt(LocalDateTime.now());
        pickTaskService.updateById(task);

        WmsOutboundOrderItem item = outboundOrderItemService.getById(task.getItemId());
        if (item != null) {
            item.setPickedQty(QtyUtils.nz(item.getPickedQty()).add(qty));
            item.setStatus(item.getPickedQty().compareTo(QtyUtils.nz(item.getOrderQty())) >= 0 ? "DONE" : "PARTIAL");
            outboundOrderItemService.updateById(item);
        }
        boolean allPicked = outboundOrderItemService.list(
                new LambdaQueryWrapper<WmsOutboundOrderItem>().eq(WmsOutboundOrderItem::getOrderId, order.getId()))
                .stream().allMatch(i -> QtyUtils.nz(i.getPickedQty()).compareTo(QtyUtils.nz(i.getOrderQty())) >= 0);
        if (allPicked && !"PICKED".equals(order.getStatus())) {
            DocStateMachine.move(DocStateMachine.OUTBOUND, order.getStatus(), "PICKED");
            order.setStatus("PICKED");
            outboundOrderService.updateById(order);
        }

        if (StringUtils.hasText(task.getWaveNo())) {
            WmsWave wave = waveService.getOne(new LambdaQueryWrapper<WmsWave>()
                    .eq(WmsWave::getWaveNo, task.getWaveNo()));
            if (wave != null && "RELEASED".equals(wave.getStatus())) {
                DocStateMachine.move(DocStateMachine.WAVE, wave.getStatus(), "PICKING");
                wave.setStatus("PICKING");
                waveService.updateById(wave);
            }
            long remaining = pickTaskService.count(new LambdaQueryWrapper<WmsPickTask>()
                    .eq(WmsPickTask::getWaveNo, task.getWaveNo())
                    .ne(WmsPickTask::getStatus, "DONE"));
            if (remaining == 0 && wave != null && "PICKING".equals(wave.getStatus())) {
                DocStateMachine.move(DocStateMachine.WAVE, wave.getStatus(), "DONE");
                wave.setStatus("DONE");
                waveService.updateById(wave);
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("taskNo", task.getTaskNo());
        result.put("orderNo", order.getOrderNo());
        result.put("waveNo", task.getWaveNo() == null ? "" : task.getWaveNo());
        result.put("qty", QtyUtils.plain(qty));
        result.put("status", "DONE");
        if (event != null) {
            mqLedgerService.recordSent(event);
        }
        idempotentService.finish(requestId, result);
        return result;
    }
}
