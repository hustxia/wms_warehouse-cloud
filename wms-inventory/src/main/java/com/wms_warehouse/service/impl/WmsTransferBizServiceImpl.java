package com.wms_warehouse.service.impl;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;

import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.statemachine.DocStateMachine;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.entity.WmsInventory;
import com.wms_warehouse.entity.WmsTransferOrder;
import com.wms_warehouse.mapper.WmsInventoryMapper;
import com.wms_warehouse.service.InventoryCoreService;
import com.wms_warehouse.service.WmsTransferBizService;
import com.wms_warehouse.service.WmsTransferOrderService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 同仓移库闭环实现（V1.2 F-01）。
 *
 * <p>关键校验顺序：
 * <ol>
 *   <li>幂等占位（重复 requestId 回放首次结果，不重复写流水）；</li>
 *   <li>单据状态机准入（CREATED → DOING）；</li>
 *   <li>来源与目标必须同仓、不同库位；</li>
 *   <li>来源库存可用量（在库 - 已分配 - 锁定）必须覆盖移库量，防止搬走已被订单占用的货；</li>
 *   <li>经 {@link InventoryCoreService} 先减后增，两条 TRANSFER 流水在同一事务提交；</li>
 *   <li>回写单据 DOING → DONE 与完成时间。</li>
 * </ol>
 */
@Service
@DS("inv")
public class WmsTransferBizServiceImpl implements WmsTransferBizService {

    private static final String ACTION = "TRANSFER_EXECUTE";
    private static final String TXN_TYPE = "TRANSFER";

    @Autowired
    private WmsTransferOrderService transferOrderService;

    @Autowired
    private WmsInventoryMapper inventoryMapper;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    @Autowired
    private WmsIdempotentService idempotentService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> execute(Long transferId, String requestId) {
        WmsTransferOrder order = transferOrderService.getById(transferId);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "移库单不存在：" + transferId);
        }
        Map<String, Object> replay = idempotentService.beginOrReplay(
                requestId, ACTION, order.getTransferNo());
        if (replay != null) {
            return replay;
        }
        DocStateMachine.require(DocStateMachine.TRANSFER, order.getStatus(), "执行移库", "CREATED");

        if (order.getFromLocation() == null || order.getToLocation() == null
                || order.getFromLocation().equals(order.getToLocation())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "同仓移库要求来源与目标库位不同");
        }
        BigDecimal qty = QtyUtils.requirePositive(order.getTransferQty(), "移库数量");
        // 移库单表没有 owner_id 列（21 张表模型为单货主口径），按「仓库+库位+SKU+批次」定位来源库存，
        // 并把来源库存的 owner 带到目标库存键上，保证移库前后货主归属不变。
        // V4.0 多货主强隔离落地后，这里改为按货主维度精确匹配。
        WmsInventory from = inventoryMapper.selectOne(new LambdaQueryWrapper<WmsInventory>()
                .eq(WmsInventory::getWarehouseId, order.getWarehouseId())
                .eq(WmsInventory::getSkuId, order.getSkuId())
                .eq(WmsInventory::getLocationId, order.getFromLocation())
                .eq(WmsInventory::getBatchNo, order.getBatchNo() == null ? "" : order.getBatchNo())
                .last("LIMIT 1"));
        if (from == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "来源库位无该 SKU/批次库存，无法移库");
        }
        BigDecimal available = QtyUtils.nz(from.getQtyOnHand())
                .subtract(QtyUtils.nz(from.getQtyAllocated()))
                .subtract(QtyUtils.nz(from.getQtyLocked()));
        if (available.compareTo(qty) < 0) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "来源库位可用量不足：" + QtyUtils.plain(available) + " < " + QtyUtils.plain(qty));
        }

        DocStateMachine.move(DocStateMachine.TRANSFER, order.getStatus(), "DOING");
        order.setStatus("DOING");
        order.setOperatorId(UserContext.getUserId());
        if (order.getOwnerId() == null) {
            order.setOwnerId(from.getOwnerId()); // V4.1 F-06：同仓移库单归属来源库存货主
        }
        transferOrderService.updateById(order);

        // 一条业务动作 = 一出一入两条流水，均经库存唯一入口
        inventoryCoreService.decreaseOnHand(from.getId(), qty, TXN_TYPE, order.getTransferNo(),
                "移库转出 → 库位 " + order.getToLocation());
        InventoryKey toKey = new InventoryKey(order.getWarehouseId(), from.getOwnerId(),
                from.getSkuId(), order.getToLocation(),
                from.getBatchNo() == null ? "" : from.getBatchNo(),
                from.getProductionDate(), from.getExpiryDate());
        WmsInventory to = inventoryCoreService.increaseOnHand(toKey, qty, TXN_TYPE, order.getTransferNo(),
                "移库转入 ← 库位 " + order.getFromLocation());

        DocStateMachine.move(DocStateMachine.TRANSFER, "DOING", "DONE");
        order.setStatus("DONE");
        order.setFinishedAt(LocalDateTime.now());
        transferOrderService.updateById(order);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("transferNo", order.getTransferNo());
        result.put("transferId", String.valueOf(order.getId()));
        result.put("qty", QtyUtils.plain(qty));
        result.put("fromInventoryId", String.valueOf(from.getId()));
        result.put("toInventoryId", String.valueOf(to.getId()));
        result.put("txnCount", 2);
        idempotentService.finish(requestId, result);
        return result;
    }
}
