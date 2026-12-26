package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 库存域监控指标（F-04）。
 *
 * <p>恒等式口径沿用 V1.1 F-08 的结论：**增量恒等式**——每条库存记录最近一条流水的
 * {@code qty_after} 必须等于当前 {@code qty_on_hand}。期初 seed 没有流水，所以不能拿
 * 「on_hand = Σ 流水」当口径（会报假差异）。
 *
 * <p>{@code @DS("inv")} 让这些查询落在库存库；主库的台账计数由调用方另行拼装。
 */
@Service
@DS("inv")
public class InventoryMonitorService {

    private final JdbcTemplate jdbcTemplate;

    public InventoryMonitorService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /** 恒等式偏离的记录数（0 表示库存与流水自洽） */
    public long identityViolations() {
        // 流水表没有 inventory_id：与对账脚本同口径，按库存业务键（仓库+货主+SKU+库位+批次）
        // 取该键最近一条流水，比较它的 qty_after 与当前在库量（期初 seed 无流水 → 不参与）。
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_inventory i "
                        + "JOIN (SELECT t.warehouse_id, t.owner_id, t.sku_id, t.location_id, t.batch_no, t.qty_after "
                        + "      FROM wms_inventory_txn t "
                        + "      JOIN (SELECT warehouse_id, owner_id, sku_id, location_id, batch_no, MAX(id) AS mid "
                        + "            FROM wms_inventory_txn WHERE deleted = 0 "
                        + "            GROUP BY warehouse_id, owner_id, sku_id, location_id, batch_no) m "
                        + "        ON m.mid = t.id) latest "
                        + "  ON latest.warehouse_id = i.warehouse_id AND latest.owner_id = i.owner_id "
                        + " AND latest.sku_id = i.sku_id AND latest.location_id = i.location_id "
                        + " AND latest.batch_no = i.batch_no "
                        + "WHERE i.deleted = 0 AND latest.qty_after <> i.qty_on_hand",
                Long.class);
        return count == null ? 0 : count;
    }

    public long inventoryRows() {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_inventory WHERE deleted = 0", Long.class);
        return count == null ? 0 : count;
    }

    public long consumeLogCount() {
        Long count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_mq_consume_log", Long.class);
        return count == null ? 0 : count;
    }

    /** 库存服务数据源自查（健康检查用） */
    public boolean ping() {
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("inventoryRows", inventoryRows());
        map.put("identityViolations", identityViolations());
        map.put("consumeLogRows", consumeLogCount());
        map.put("dbUp", ping());
        return map;
    }
}
