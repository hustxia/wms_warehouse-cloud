package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.entity.WmsInventoryLock;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * V8.2 盘点差异审核闭环的库存域桥（@DS("inv") 标在方法上）。
 *
 * <p>为什么需要这层：V8.2 单据表（{@code wms_stocktake_diff} / {@code wms_stocktake_adjust} /
 * {@code wms_stocktake_diff_reason}）在主库 wms_warehouse（内置审批流 {@code BuiltinFlowService}
 * 要直接 UPDATE 主库业务表），而盘点明细/冻结/库存都在 wms_inventory 库。
 * 主库上下文里不能直接调 MyBatis 库存 Mapper（会路由到主库的同名表），
 * 所以库存域读写集中放在这里，按 V3.2 {@code V32InvQuery} 的既有写法加方法级 {@code @DS("inv")}。
 *
 * <p><b>铁律</b>：本类只做「解冻 / 读库存行 / 读库存流水是否存在 / 盘点单状态收口」，
 * 任何数量调整都经 {@link InventoryCoreService}（同一入口写流水），不在这里写 qty_*。
 */
@Service
public class V82InvBridge {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    @Autowired
    private WmsInventoryLockService inventoryLockService;

    /**
     * 释放某盘点单的全部冻结（盘点专用的 LOCK 记录）。
     *
     * @return 实际释放的冻结行数
     */
    @DS("inv")
    public int releaseStocktakeLocks(String stocktakeNo, String lockType) {
        if (stocktakeNo == null || stocktakeNo.isBlank()) {
            return 0;
        }
        List<WmsInventoryLock> locks = inventoryLockService.list(new LambdaQueryWrapper<WmsInventoryLock>()
                .eq(WmsInventoryLock::getRefOrderNo, stocktakeNo)
                .eq(WmsInventoryLock::getStatus, 1));
        int released = 0;
        for (WmsInventoryLock lock : locks) {
            inventoryCoreService.unlock(lock.getInventoryId(), QtyUtils.nz(lock.getLockedQty()),
                    lockType, stocktakeNo);
            lock.setStatus(0);
            lock.setReleasedAt(LocalDateTime.now());
            inventoryLockService.updateById(lock);
            released++;
        }
        return released;
    }

    /** 库存行（含批次/效期，用于构造 InventoryKey 与盘盈入库）。 */
    @DS("inv")
    public Map<String, Object> inventoryRow(Long inventoryId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, warehouse_id, owner_id, sku_id, location_id, batch_no, production_date, expiry_date, "
                        + "owner_type, qty_on_hand, qty_allocated, qty_locked FROM wms_inventory "
                        + "WHERE id = ? AND deleted = 0",
                inventoryId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * 该调整单号是否已经对该库存写过 ADJUST 流水（跨库重试的幂等判据）。
     * wms_inventory_txn 没有 inventory_id 列，按库存维度键（仓/货主/SKU/库位/批次）定位。
     */
    @DS("inv")
    public boolean adjustTxnExists(String adjustNo, Map<String, Object> inv) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_inventory_txn WHERE txn_type = 'ADJUST' AND ref_order_no = ? "
                        + "AND warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ? AND batch_no = ?",
                Integer.class, adjustNo,
                inv.get("warehouse_id"), inv.get("owner_id"), inv.get("sku_id"),
                inv.get("location_id"), inv.get("batch_no") == null ? "" : String.valueOf(inv.get("batch_no")));
        return n != null && n > 0;
    }

    /** 盘点单表头（只读，主库上下文里读库存库的表必须走这里）。 */
    @DS("inv")
    public Map<String, Object> stocktakeOrder(Long stocktakeId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT id, stocktake_no, warehouse_id, zone_id, stocktake_type, status "
                        + "FROM wms_stocktake_order WHERE id = ? AND deleted = 0", stocktakeId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 该盘点单下「已录实盘且差异不为 0」的明细快照（差异行的唯一来源）。 */
    @DS("inv")
    public List<Map<String, Object>> diffItems(Long stocktakeId) {
        return jdbcTemplate.queryForList(
                "SELECT i.id AS item_id, i.inventory_id, i.sku_id, i.location_id, i.batch_no, "
                        + "i.system_qty, i.counted_qty, i.diff_qty "
                        + "FROM wms_stocktake_item i "
                        + "WHERE i.stocktake_id = ? AND i.deleted = 0 AND i.counted_qty IS NOT NULL AND i.diff_qty <> 0 "
                        + "ORDER BY i.id", stocktakeId);
    }

    /** 库存行货主（差异行冗余货主用；一次取回避免逐行查）。 */
    @DS("inv")
    public List<Map<String, Object>> ownerOfInventories(Long stocktakeId) {
        return jdbcTemplate.queryForList(
                "SELECT i.id AS item_id, v.owner_id AS owner_id FROM wms_stocktake_item i "
                        + "LEFT JOIN wms_inventory v ON v.id = i.inventory_id "
                        + "WHERE i.stocktake_id = ? AND i.deleted = 0", stocktakeId);
    }

    /** 调整完成后盘点单收口：FROZEN→CONFIRMED，并把已录实盘的明细置为 CONFIRMED（不动任何数量）。 */
    @DS("inv")
    public int markOrderConfirmed(Long stocktakeId) {
        int n = jdbcTemplate.update(
                "UPDATE wms_stocktake_order SET status = 'CONFIRMED', confirmed_at = NOW() "
                        + "WHERE id = ? AND deleted = 0 AND status = 'FROZEN'", stocktakeId);
        if (n == 1) {
            jdbcTemplate.update(
                    "UPDATE wms_stocktake_item SET status = 'CONFIRMED' "
                            + "WHERE stocktake_id = ? AND deleted = 0 AND counted_qty IS NOT NULL "
                            + "AND status <> 'CONFIRMED'", stocktakeId);
        }
        return n;
    }

    /** 当前在库量（盘亏前置校验用，避免硬调到负数）。 */
    @DS("inv")
    public BigDecimal onHandOf(Long inventoryId) {
        List<BigDecimal> rows = jdbcTemplate.queryForList(
                "SELECT qty_on_hand FROM wms_inventory WHERE id = ? AND deleted = 0", BigDecimal.class, inventoryId);
        return rows.isEmpty() || rows.get(0) == null ? BigDecimal.ZERO : rows.get(0);
    }
}
