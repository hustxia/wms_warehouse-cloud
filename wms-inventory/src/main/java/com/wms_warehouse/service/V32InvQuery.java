package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * V3.2 库存域只读定位（@DS("inv") 标在方法上，不写数量、不走 JdbcTemplate 跨库直改）。
 */
@Service
public class V32InvQuery {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DS("inv")
    public Long findInventoryId(Long warehouseId, Long skuId, Long locationId, String batchNo) {
        String batch = batchNo == null ? "" : batchNo.trim();
        List<Long> rows = jdbcTemplate.queryForList(
                "SELECT id FROM wms_inventory WHERE deleted=0 AND warehouse_id=? AND owner_id=1001 "
                        + "AND sku_id=? AND location_id=? AND batch_no=? LIMIT 1",
                Long.class, warehouseId, skuId, locationId, batch);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** V3.2 F-09 预警扫描：库存域只读查询，按规则类型分别取命中业务键与详情 */
    @DS("inv")
    public List<Map<String, Object>> alertRows(String ruleType, Long warehouseId, Long skuId, java.math.BigDecimal threshold) {
        String wh = warehouseId == null ? "" : " AND warehouse_id = " + warehouseId;
        String sk = skuId == null ? "" : " AND sku_id = " + skuId;
        return switch (ruleType) {
            case "OUT_OF_STOCK" -> jdbcTemplate.queryForList(
                    "SELECT sku_id, warehouse_id, qty_available AS value FROM wms_inventory "
                            + "WHERE deleted=0" + wh + sk + " AND qty_available < " + threshold
                            + " LIMIT 100");
            case "OVER_STOCK" -> jdbcTemplate.queryForList(
                    "SELECT sku_id, warehouse_id, SUM(qty_on_hand) AS value FROM wms_inventory "
                            + "WHERE deleted=0" + wh + sk + " GROUP BY sku_id, warehouse_id "
                            + "HAVING SUM(qty_on_hand) > " + threshold + " LIMIT 100");
            case "EXPIRY" -> jdbcTemplate.queryForList(
                    "SELECT sku_id, warehouse_id, batch_no, expiry_date, qty_on_hand AS value FROM wms_inventory "
                            + "WHERE deleted=0" + wh + sk + " AND qty_on_hand > 0 AND expiry_date IS NOT NULL "
                            + "AND expiry_date <= DATE_ADD(CURDATE(), INTERVAL " + threshold.intValue() + " DAY) LIMIT 100");
            default -> List.of();
        };
    }

    /** V3.2 F-11/F-12：库存与吞吐只读聚合 */
    @DS("inv")
    public List<Map<String, Object>> query(String sql, Object... args) {
        return jdbcTemplate.queryForList(sql, args);
    }
}
