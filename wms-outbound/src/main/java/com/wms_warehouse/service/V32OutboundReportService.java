package com.wms_warehouse.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-11：出库履约概览（只读）。
 *
 * <p>全部取自 wms_outbound_order / wms_outbound_order_item 实时数据；
 * 数量口径与列表一致：order_qty / picked_qty / shipped_qty 直接求和，不另造口径。
 */
@Service
public class V32OutboundReportService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> fulfillment(Long warehouseId) {
        List<Map<String, Object>> statusRows = jdbcTemplate.queryForList(
                "SELECT status, COUNT(*) AS order_count FROM wms_outbound_order WHERE deleted=0 "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY status", warehouseId, warehouseId);
        List<Map<String, Object>> qtyRows = jdbcTemplate.queryForList(
                "SELECT o.status AS status, COALESCE(SUM(oi.order_qty),0) AS order_qty, "
                        + "COALESCE(SUM(oi.picked_qty),0) AS picked_qty, COALESCE(SUM(oi.shipped_qty),0) AS shipped_qty "
                        + "FROM wms_outbound_order o LEFT JOIN wms_outbound_order_item oi "
                        + "ON oi.order_id = o.id AND oi.deleted=0 "
                        + "WHERE o.deleted=0 AND (? IS NULL OR o.warehouse_id=?) GROUP BY o.status",
                warehouseId, warehouseId);
        Map<String, Map<String, Object>> qtyByStatus = new LinkedHashMap<>();
        for (Map<String, Object> r : qtyRows) {
            qtyByStatus.put(String.valueOf(r.get("status")), r);
        }
        BigDecimal avgHours = jdbcTemplate.queryForObject(
                "SELECT COALESCE(ROUND(AVG(TIMESTAMPDIFF(MINUTE, created_at, updated_at))/60,2),0) "
                        + "FROM wms_outbound_order WHERE deleted=0 AND status='SHIPPED' "
                        + "AND (? IS NULL OR warehouse_id=?)", BigDecimal.class, warehouseId, warehouseId);
        List<Map<String, Object>> rows = new ArrayList<>();
        int totalOrders = 0;
        int shippedOrders = 0;
        int cancelledOrders = 0;
        BigDecimal totalOrderQty = BigDecimal.ZERO;
        BigDecimal totalPickedQty = BigDecimal.ZERO;
        BigDecimal totalShippedQty = BigDecimal.ZERO;
        for (Map<String, Object> s : statusRows) {
            String status = String.valueOf(s.get("status"));
            int count = ((Number) s.get("order_count")).intValue();
            Map<String, Object> q = qtyByStatus.get(status);
            BigDecimal orderQty = q == null ? BigDecimal.ZERO : dec(q.get("order_qty"));
            BigDecimal pickedQty = q == null ? BigDecimal.ZERO : dec(q.get("picked_qty"));
            BigDecimal shippedQty = q == null ? BigDecimal.ZERO : dec(q.get("shipped_qty"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("status", status);
            row.put("orderCount", count);
            row.put("orderQty", orderQty);
            row.put("pickedQty", pickedQty);
            row.put("shippedQty", shippedQty);
            rows.add(row);
            totalOrders += count;
            if ("SHIPPED".equals(status)) shippedOrders += count;
            if ("CANCELLED".equals(status)) cancelledOrders += count;
            totalOrderQty = totalOrderQty.add(orderQty);
            totalPickedQty = totalPickedQty.add(pickedQty);
            totalShippedQty = totalShippedQty.add(shippedQty);
        }
        rows.sort((a, b) -> Integer.compare(((Number) b.get("orderCount")).intValue(),
                ((Number) a.get("orderCount")).intValue()));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalOrders", totalOrders);
        summary.put("shippedOrders", shippedOrders);
        summary.put("cancelledOrders", cancelledOrders);
        summary.put("inProgressOrders", totalOrders - shippedOrders - cancelledOrders);
        summary.put("shipRate", totalOrders > 0
                ? BigDecimal.valueOf(shippedOrders).divide(BigDecimal.valueOf(totalOrders), 4, RoundingMode.HALF_UP)
                : BigDecimal.ZERO);
        summary.put("totalOrderQty", totalOrderQty);
        summary.put("totalPickedQty", totalPickedQty);
        summary.put("totalShippedQty", totalShippedQty);
        summary.put("fulfillmentRate", totalOrderQty.signum() > 0
                ? totalShippedQty.divide(totalOrderQty, 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("avgFulfillHours", avgHours == null ? BigDecimal.ZERO : avgHours);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_outbound_order（deleted=0）按 status 汇总订单数与明细 order_qty/picked_qty/shipped_qty；"
                + "发运率=SHIPPED 单数/总单数；平均履约时长=AVG(SHIPPED 单 updated_at-created_at) 小时");
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    private static BigDecimal dec(Object o) {
        if (o == null) return BigDecimal.ZERO;
        if (o instanceof BigDecimal b) return b;
        return new BigDecimal(String.valueOf(o));
    }
}
