package com.wms_warehouse.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wms_warehouse.client.InventoryClient;
import com.wms_warehouse.common.api.AllocateItemRequest;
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
import com.wms_warehouse.dto.biz.AllocateRequest;
import com.wms_warehouse.dto.biz.PickRequest;
import com.wms_warehouse.dto.biz.ShipRequest;
import com.wms_warehouse.entity.WmsOutboundOrder;
import com.wms_warehouse.entity.WmsOutboundOrderItem;
import com.wms_warehouse.entity.WmsPickTask;
import com.wms_warehouse.entity.WmsShipment;
import com.wms_warehouse.service.WmsOutboundBizService;
import com.wms_warehouse.service.OpenCallbackService;
import com.wms_warehouse.service.WmsOutboundOrderItemService;
import com.wms_warehouse.service.WmsOutboundOrderService;
import com.wms_warehouse.service.WmsPickTaskService;
import com.wms_warehouse.service.WmsShipmentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 出库业务闭环实现（微服务版）。
 *
 * <p><b>职责边界</b>：本服务只管单据状态、单据数量字段、拣货任务与发货单；
 * 库存占用与扣减全部交给 wms-inventory（{@link InventoryClient}）。
 * 分配策略（FEFO）也在库存侧——换策略不该动出库服务的代码。
 *
 * <p><b>事务边界（V2.0 F-01 已改造）</b>：{@code pick} 的跨服务库存扣减改走 RocketMQ 事务消息——
 * 发半消息 → 本地事务（单据/拣货任务 + 消息台账）提交后消息才对库存侧可见，因此
 * 「远程成功、本地失败」不再发生；库存服务宕机时消息留在 broker，恢复后自动消费至最终一致。
 * 生产端在提交后有界等待消费结果（{@code inventorySync}），超时即降级为最终一致。
 * {@code app.mq.enabled=false} 时回落 V1.x 的 Feign 同步路径（先远程后本地 + 对账兜底）。
 */
@Slf4j
@Service
public class WmsOutboundBizServiceImpl implements WmsOutboundBizService {

    private static final String ACTION_ALLOCATE = "ALLOCATE";
    private static final String ACTION_PICK = "PICK";
    private static final String ACTION_SHIP = "SHIP";
    private static final String ACTION_CANCEL_ALLOCATE = "CANCEL_ALLOCATE";

    @Autowired
    private WmsOutboundOrderService outboundOrderService;

    @Autowired
    private WmsOutboundOrderItemService outboundOrderItemService;

    @Autowired
    private WmsPickTaskService pickTaskService;

    @Autowired
    private WmsShipmentService shipmentService;

    /** V3.3 F-02：发运成功后给开放接口单据入队状态回传 */
    @Autowired
    private OpenCallbackService openCallbackService;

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

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** MQ 关闭时 publisher 不存在，必须用 ObjectProvider 取，不能直接 @Autowired */
    @Autowired
    private ObjectProvider<InventoryEventPublisher> eventPublisherProvider;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> allocate(Long orderId, AllocateRequest request) {
        WmsOutboundOrder order = requireOrder(orderId);
        Map<String, Object> replay = idempotentService.beginOrReplay(
                request.getRequestId(), ACTION_ALLOCATE, order.getOrderNo());
        if (replay != null) {
            return replay;
        }
        // V5.3 M4-5：提交过审核节点的出库单必须审批通过才允许分配（未提交审核的单 audit_status 默认 APPROVED 直通）
        String auditStatus = order.getAuditStatus();
        if ("PENDING".equals(auditStatus)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "出库单待审核，不可分配（请先完成审核）");
        }
        if ("REJECTED".equals(auditStatus)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "出库单审核已拒绝，不可分配");
        }
        // V5.4 M19-1：关联增值工单未完工（CREATED/IN_PROGRESS）时禁止分配出库
        Integer pendingVas = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_vas_work_order WHERE ref_order_no = ? "
                        + "AND status IN ('CREATED','IN_PROGRESS') AND deleted = 0",
                Integer.class, order.getOrderNo());
        if (pendingVas != null && pendingVas > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "关联增值工单未完工，禁止出库：" + order.getOrderNo());
        }
        DocStateMachine.require(DocStateMachine.OUTBOUND, order.getStatus(), "分配", "CREATED", "PARTIAL");

        Map<Long, WmsOutboundOrderItem> items = loadItems(orderId);
        List<Map<String, Object>> itemResults = new ArrayList<>();
        boolean anyAllocated = false;
        boolean allSatisfied = true;

        for (WmsOutboundOrderItem item : items.values()) {
            BigDecimal orderQty = QtyUtils.nz(item.getOrderQty());
            BigDecimal need = orderQty.subtract(QtyUtils.nz(item.getAllocatedQty()));
            List<Map<String, Object>> slices = new ArrayList<>();

            if (need.signum() > 0) {
                AllocateItemRequest allocateItem = new AllocateItemRequest();
                allocateItem.setOrderId(orderId);
                allocateItem.setOrderNo(order.getOrderNo());
                allocateItem.setWarehouseId(order.getWarehouseId());
                allocateItem.setOwnerId(order.getOwnerId());
                allocateItem.setItemId(item.getId());
                allocateItem.setSkuId(item.getSkuId());
                allocateItem.setNeedQty(need);

                for (AllocationSlice slice : inventoryClient.allocateItemOrThrow(allocateItem)) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("inventoryId", String.valueOf(slice.getInventoryId()));
                    row.put("batchNo", slice.getBatchNo());
                    row.put("locationId", String.valueOf(slice.getLocationId()));
                    row.put("qty", slice.getQty());
                    slices.add(row);
                    need = need.subtract(QtyUtils.nz(slice.getQty()));
                }
            }

            BigDecimal allocated = orderQty.subtract(need);
            item.setAllocatedQty(allocated);
            item.setStatus(allocated.compareTo(orderQty) >= 0 ? "DONE"
                    : allocated.signum() > 0 ? "PARTIAL" : "PENDING");
            outboundOrderItemService.updateById(item);

            anyAllocated = anyAllocated || allocated.signum() > 0;
            allSatisfied = allSatisfied && "DONE".equals(item.getStatus());

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", String.valueOf(item.getId()));
            row.put("allocatedQty", allocated);
            row.put("shortageQty", need.signum() > 0 ? need : BigDecimal.ZERO);
            row.put("allocations", slices);
            itemResults.add(row);
        }

        String next = allSatisfied ? "ALLOCATED" : anyAllocated ? "PARTIAL" : "CREATED";
        DocStateMachine.move(DocStateMachine.OUTBOUND, order.getStatus(), next);
        order.setStatus(next);
        outboundOrderService.updateById(order);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", order.getOrderNo());
        result.put("status", next);
        result.put("items", itemResults);
        idempotentService.finish(request.getRequestId(), result);
        return result;
    }

    @Override
    public Map<String, Object> pick(Long orderId, PickRequest request) {
        InventoryEventPublisher publisher = eventPublisherProvider.getIfAvailable();
        if (!mqProperties.isEnabled() || publisher == null) {
            log.info("[F-01] MQ 未启用，出库拣货回落 Feign 同步路径 orderId={}", orderId);
            return transactionTemplate.execute(status -> doPick(orderId, request, null));
        }
        // 重复请求要在发半消息之前挡住：否则新 eventId 会被消费端当成新事件再扣一遍库存
        Map<String, Object> replay = idempotentService.findFinished(request.getRequestId());
        if (replay != null) {
            return replay;
        }
        WmsOutboundOrder order = requireOrder(orderId);
        InventoryEvent event = buildPickEvent(order, request);

        InventoryEventPublisher.PublishOutcome outcome = publisher.publish(event,
                () -> transactionTemplate.execute(status -> doPick(orderId, request, event)));
        Map<String, Object> result = outcome.getLocalResult();
        boolean synced = publisher.awaitConsumed(event.getEventId());
        result.put("inventorySync", synced);
        if (!synced) {
            log.warn("[F-01] 库存侧未在等待窗口内确认，降级为最终一致 eventId={} 单据={}",
                    event.getEventId(), order.getOrderNo());
        }
        return result;
    }

    /**
     * 拣货本地事务体：只写出库侧的表（单据/明细/拣货任务），并在同一事务里写消息台账。
     *
     * <p>两条路径共用本方法：{@code event == null} 为 Feign 同步回落（自己调库存扣减），
     * 否则库存扣减交给消费端，本端只从只读切片端点取分布来建拣货任务（不写库存）。
     *
     * @param event 事务消息事件；{@code null} 表示独立调用/Feign 回落
     */
    private Map<String, Object> doPick(Long orderId, PickRequest request, InventoryEvent event) {
        WmsOutboundOrder order = requireOrder(orderId);
        Map<String, Object> replay = idempotentService.beginOrReplay(
                request.getRequestId(), ACTION_PICK, order.getOrderNo());
        if (replay != null) {
            return replay;
        }
        DocStateMachine.require(DocStateMachine.OUTBOUND, order.getStatus(), "拣货",
                "ALLOCATED", "PARTIAL", "PICKING");

        Map<Long, WmsOutboundOrderItem> items = loadItems(orderId);
        BigDecimal totalPicked = BigDecimal.ZERO;
        // 事件模式：只读分配切片（不写库存），按明细汇总后给每行建拣货任务
        Map<Long, List<AllocationSlice>> slicesByItem = event == null ? Map.of()
                : inventoryClient.allocationsByOrderOrThrow(orderId).stream()
                        .collect(Collectors.groupingBy(AllocationSlice::getItemId));

        for (PickRequest.Item reqItem : request.getItems()) {
            WmsOutboundOrderItem item = items.get(reqItem.getItemId());
            if (item == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "出库单明细不存在：" + reqItem.getItemId());
            }
            BigDecimal qty = QtyUtils.requirePositive(reqItem.getPickedQty(), "拣货数量");
            BigDecimal allocated = QtyUtils.nz(item.getAllocatedQty());
            BigDecimal pickedAlready = QtyUtils.nz(item.getPickedQty());
            if (pickedAlready.add(qty).compareTo(allocated) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "第 " + item.getLineNo() + " 行拣货数量超过已分配数量（已分配 "
                                + QtyUtils.plain(allocated) + "，已拣 " + QtyUtils.plain(pickedAlready) + "）");
            }

            List<AllocationSlice> slices;
            if (event == null) {
                PickItemRequest pickItem = new PickItemRequest();
                pickItem.setOrderId(orderId);
                pickItem.setOrderNo(order.getOrderNo());
                pickItem.setItemId(item.getId());
                pickItem.setQty(qty);
                slices = inventoryClient.pickItemOrThrow(pickItem);
            } else {
                slices = splitAcrossSlices(slicesByItem.getOrDefault(item.getId(), List.of()), qty);
            }

            for (AllocationSlice slice : slices) {
                WmsPickTask task = new WmsPickTask();
                task.setTaskNo(QtyUtils.nextNo("PK"));
                task.setOrderId(orderId);
                task.setOwnerId(order.getOwnerId());
                task.setItemId(item.getId());
                task.setAllocationId(slice.getAllocationId());
                task.setSkuId(item.getSkuId());
                task.setLocationId(slice.getLocationId());
                task.setBatchNo(slice.getBatchNo() == null ? "" : slice.getBatchNo());
                task.setTaskQty(slice.getQty());
                task.setPickedQty(slice.getQty());
                task.setStatus("DONE");
                task.setAssigneeId(UserContext.getUserId());
                task.setCreatedAt(LocalDateTime.now());
                task.setFinishedAt(LocalDateTime.now());
                pickTaskService.save(task);
            }

            item.setPickedQty(pickedAlready.add(qty));
            item.setStatus(item.getPickedQty().compareTo(QtyUtils.nz(item.getOrderQty())) >= 0 ? "DONE" : "PARTIAL");
            outboundOrderItemService.updateById(item);
            totalPicked = totalPicked.add(qty);
        }

        boolean allPicked = items.values().stream()
                .allMatch(i -> QtyUtils.nz(i.getPickedQty()).compareTo(QtyUtils.nz(i.getOrderQty())) >= 0);
        String next = allPicked ? "PICKED" : "PICKING";
        DocStateMachine.move(DocStateMachine.OUTBOUND, order.getStatus(), next);
        order.setStatus(next);
        outboundOrderService.updateById(order);
        // V3.3 F-02：全部拣完入队 PICKED 回传；部分拣货仍是 PICKING，不产生事件
        if ("PICKED".equals(next)) {
            openCallbackService.enqueueForOrder(order, "PICKED");
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", order.getOrderNo());
        result.put("status", next);
        result.put("pickedQty", totalPicked);
        if (event != null) {
            mqLedgerService.recordSent(event);
        }
        idempotentService.finish(request.getRequestId(), result);
        return result;
    }

    /**
     * 组装拣货事件（只读校验，不写库）：校验放发半消息之前，参数错误同步报错，
     * 不会变成一条注定消费失败的消息。
     */
    private InventoryEvent buildPickEvent(WmsOutboundOrder order, PickRequest request) {
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "拣货明细不能为空");
        }
        Map<Long, WmsOutboundOrderItem> items = loadItems(order.getId());
        InventoryEvent event = new InventoryEvent();
        event.setEventId(UUID.randomUUID().toString().replace("-", ""));
        event.setEventType(MqConst.TYPE_OUTBOUND_PICK);
        event.setBizKey(order.getOrderNo());
        event.setOrderId(order.getId());
        event.setTraceId(TraceContext.getOrNew());
        event.setOccurredAt(System.currentTimeMillis());
        for (PickRequest.Item reqItem : request.getItems()) {
            WmsOutboundOrderItem item = items.get(reqItem.getItemId());
            if (item == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "出库单明细不存在：" + reqItem.getItemId());
            }
            BigDecimal qty = QtyUtils.requirePositive(reqItem.getPickedQty(), "拣货数量");
            BigDecimal allocated = QtyUtils.nz(item.getAllocatedQty());
            BigDecimal pickedAlready = QtyUtils.nz(item.getPickedQty());
            if (pickedAlready.add(qty).compareTo(allocated) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "第 " + item.getLineNo() + " 行拣货数量超过已分配数量（已分配 "
                                + QtyUtils.plain(allocated) + "，已拣 " + QtyUtils.plain(pickedAlready) + "）");
            }
            InventoryEvent.Line line = new InventoryEvent.Line();
            line.setItemId(item.getId());
            line.setQty(qty);
            line.setTxnType("PICK");
            line.setRemark("出库拣货 " + order.getOrderNo());
            event.getLines().add(line);
        }
        return event;
    }

    /** 与库存侧 pick 的消耗顺序一致（allocation id 升序），把本次拣货量摊到各分配切片上用于建任务 */
    private List<AllocationSlice> splitAcrossSlices(List<AllocationSlice> slices, BigDecimal qty) {
        List<AllocationSlice> out = new ArrayList<>();
        BigDecimal remain = qty;
        for (AllocationSlice slice : slices) {
            if (remain.signum() <= 0) {
                break;
            }
            BigDecimal take = remain.min(QtyUtils.nz(slice.getQty()));
            if (take.signum() <= 0) {
                continue;
            }
            AllocationSlice part = new AllocationSlice();
            part.setAllocationId(slice.getAllocationId());
            part.setItemId(slice.getItemId());
            part.setInventoryId(slice.getInventoryId());
            part.setLocationId(slice.getLocationId());
            part.setBatchNo(slice.getBatchNo());
            part.setQty(take);
            out.add(part);
            remain = remain.subtract(take);
        }
        if (remain.signum() > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "分配不足，还差 " + QtyUtils.plain(remain) + "，请重新分配");
        }
        return out;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> ship(Long orderId, ShipRequest request) {
        WmsOutboundOrder order = requireOrder(orderId);
        Map<String, Object> replay = idempotentService.beginOrReplay(
                request.getRequestId(), ACTION_SHIP, order.getOrderNo());
        if (replay != null) {
            return replay;
        }
        // 只允许「已拣货」发运：部分拣货就发运，等于让客户替仓库背缺货
        DocStateMachine.require(DocStateMachine.OUTBOUND, order.getStatus(), "发运", "PICKED");

        Map<Long, WmsOutboundOrderItem> items = loadItems(orderId);
        for (WmsOutboundOrderItem item : items.values()) {
            item.setShippedQty(QtyUtils.nz(item.getPickedQty()));
            outboundOrderItemService.updateById(item);
        }

        WmsShipment shipment = new WmsShipment();
        shipment.setShipmentNo(QtyUtils.nextNo("SH"));
        shipment.setOrderId(orderId);
        shipment.setOwnerId(order.getOwnerId());
        shipment.setCarrier(request.getCarrier());
        shipment.setTrackingNo(request.getTrackingNo());
        shipment.setPackageCount(1);
        shipment.setStatus("SHIPPED");
        shipment.setShippedAt(LocalDateTime.now());
        shipment.setCreatedAt(LocalDateTime.now());
        shipmentService.save(shipment);

        DocStateMachine.move(DocStateMachine.OUTBOUND, order.getStatus(), "SHIPPED");
        order.setStatus("SHIPPED");
        order.setCarrier(request.getCarrier());
        order.setTrackingNo(request.getTrackingNo());
        outboundOrderService.updateById(order);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", order.getOrderNo());
        result.put("status", "SHIPPED");
        result.put("shipmentNo", shipment.getShipmentNo());
        // 只有来自开放接口的单（有外部映射）才会真的入队；回传失败不影响发运结果
        openCallbackService.enqueueForOrder(order, "SHIPPED");
        idempotentService.finish(request.getRequestId(), result);
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> cancelAllocate(Long orderId, String requestId) {
        WmsOutboundOrder order = requireOrder(orderId);
        Map<String, Object> replay = idempotentService.beginOrReplay(
                requestId, ACTION_CANCEL_ALLOCATE, order.getOrderNo());
        if (replay != null) {
            return replay;
        }
        DocStateMachine.require(DocStateMachine.OUTBOUND, order.getStatus(), "取消分配", "ALLOCATED", "PARTIAL");

        PickItemRequest release = new PickItemRequest();
        release.setOrderId(orderId);
        release.setOrderNo(order.getOrderNo());
        int released = inventoryClient.releaseOrderOrThrow(release);

        Map<Long, WmsOutboundOrderItem> items = loadItems(orderId);
        for (WmsOutboundOrderItem item : items.values()) {
            item.setAllocatedQty(BigDecimal.ZERO);
            item.setStatus("PENDING");
            outboundOrderItemService.updateById(item);
        }

        DocStateMachine.move(DocStateMachine.OUTBOUND, order.getStatus(), "CREATED");
        order.setStatus("CREATED");
        outboundOrderService.updateById(order);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orderNo", order.getOrderNo());
        result.put("status", "CREATED");
        result.put("releasedCount", released);
        idempotentService.finish(requestId, result);
        return result;
    }

    private WmsOutboundOrder requireOrder(Long orderId) {
        WmsOutboundOrder order = outboundOrderService.getById(orderId);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在");
        }
        return order;
    }

    private Map<Long, WmsOutboundOrderItem> loadItems(Long orderId) {
        List<WmsOutboundOrderItem> list = outboundOrderItemService.list(
                new LambdaQueryWrapper<WmsOutboundOrderItem>()
                        .eq(WmsOutboundOrderItem::getOrderId, orderId)
                        .orderByAsc(WmsOutboundOrderItem::getLineNo));
        if (list.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "出库单没有明细行");
        }
        return list.stream().collect(Collectors.toMap(WmsOutboundOrderItem::getId, Function.identity(),
                (a, b) -> a, LinkedHashMap::new));
    }
}
