package com.wms_warehouse.service;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-11/F-12：报表扩展与四类运营看板（只读聚合）。
 *
 * <p>数据源分工：主库（wms_location / wms_sku / 单据 / 异常 / 预警）走默认 JdbcTemplate；
 * 库存域（wms_inventory / wms_inventory_txn / wms_stocktake_*）一律经 {@link V32InvQuery}（@DS("inv")）。
 * 所有报表返回 {@code rows} 与 {@code caliber}（口径说明），导出端点复用同一方法结果，保证同口径。
 */
@Service
public class V32ReportService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private V32InvQuery invQuery;

    // ------------------------------------------------------------------ F-11 报表

    /** 库位利用率：在库量（含已分配/锁定/可用） vs wms_location.max_capacity。 */
    public Map<String, Object> locationUtilization(Long warehouseId) {
        List<Map<String, Object>> locs = jdbcTemplate.queryForList(
                "SELECT id, warehouse_id, zone_id, location_code, location_type, max_capacity, status "
                        + "FROM wms_location WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) ORDER BY warehouse_id, id",
                warehouseId, warehouseId);
        List<Map<String, Object>> invRows = invQuery.query(
                "SELECT location_id, COUNT(*) AS batch_count, COUNT(DISTINCT sku_id) AS sku_count, "
                        + "COALESCE(SUM(qty_on_hand),0) AS on_hand, COALESCE(SUM(qty_allocated),0) AS allocated, "
                        + "COALESCE(SUM(qty_locked),0) AS locked, COALESCE(SUM(qty_available),0) AS available "
                        + "FROM wms_inventory WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) GROUP BY location_id",
                warehouseId, warehouseId);
        Map<Long, Map<String, Object>> agg = new LinkedHashMap<>();
        for (Map<String, Object> r : invRows) {
            if (r.get("location_id") != null) {
                agg.put(((Number) r.get("location_id")).longValue(), r);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        int usedCount = 0;
        int fullCount = 0;
        int noCapacityCount = 0;
        BigDecimal rateSum = BigDecimal.ZERO;
        BigDecimal totalOnHand = BigDecimal.ZERO;
        for (Map<String, Object> loc : locs) {
            Long locId = ((Number) loc.get("id")).longValue();
            Map<String, Object> a = agg.get(locId);
            BigDecimal onHand = a == null ? BigDecimal.ZERO : dec(a.get("on_hand"));
            BigDecimal allocated = a == null ? BigDecimal.ZERO : dec(a.get("allocated"));
            BigDecimal locked = a == null ? BigDecimal.ZERO : dec(a.get("locked"));
            BigDecimal available = a == null ? BigDecimal.ZERO : dec(a.get("available"));
            BigDecimal maxCap = dec(loc.get("max_capacity"));
            boolean noCapacity = maxCap.signum() <= 0;
            BigDecimal rate = noCapacity
                    ? BigDecimal.ZERO : onHand.divide(maxCap, 4, RoundingMode.HALF_UP);
            String status;
            if (noCapacity) {
                // V3.3 D-01：容量未配置库位单独标记，不再拉低平均利用率
                status = "NO_CAPACITY";
                noCapacityCount++;
            } else if (onHand.signum() <= 0) {
                status = "IDLE";
            } else if (rate.compareTo(BigDecimal.ONE) >= 0) {
                status = "FULL";
                fullCount++;
            } else {
                status = "NORMAL";
            }
            if (onHand.signum() > 0) usedCount++;
            if (!noCapacity) {
                rateSum = rateSum.add(rate);
            }
            totalOnHand = totalOnHand.add(onHand);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("locationId", String.valueOf(locId));
            row.put("locationCode", loc.get("location_code"));
            row.put("warehouseId", String.valueOf(loc.get("warehouse_id")));
            row.put("zoneId", loc.get("zone_id") == null ? null : String.valueOf(loc.get("zone_id")));
            row.put("locationType", loc.get("location_type"));
            row.put("locationTypeLabel", labelLocationType(loc.get("location_type")));
            row.put("maxCapacity", maxCap);
            row.put("onHand", onHand);
            row.put("allocated", allocated);
            row.put("locked", locked);
            row.put("available", available);
            row.put("utilizationRate", rate);
            row.put("skuCount", a == null ? 0 : intOf(a.get("sku_count")));
            row.put("batchCount", a == null ? 0 : intOf(a.get("batch_count")));
            row.put("status", status);
            row.put("statusLabel", labelLocationStatus(status));
            rows.add(row);
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("utilizationRate"))).reversed());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("locationCount", rows.size());
        summary.put("usedCount", usedCount);
        summary.put("idleCount", rows.size() - usedCount);
        summary.put("fullCount", fullCount);
        int capCount = rows.size() - noCapacityCount;
        summary.put("noCapacityCount", noCapacityCount);
        // V3.3 D-01：仅统计容量已配置库位的平均利用率
        summary.put("avgUtilizationRate", capCount == 0 ? BigDecimal.ZERO
                : rateSum.divide(BigDecimal.valueOf(capCount), 4, RoundingMode.HALF_UP));
        summary.put("totalOnHand", totalOnHand);

        List<Map<String, Object>> zoneSummary = buildZoneSummary(warehouseId, rows);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "在库量=wms_inventory.qty_on_hand 按库位汇总；利用率=在库量/wms_location.max_capacity；"
                + "V3.3 平均利用率仅统计 max_capacity>0 的库位，容量未配置库位单列 noCapacityCount 且 status=NO_CAPACITY");
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("noCapacityCount", noCapacityCount);
        out.put("zoneSummary", zoneSummary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** V3.3 F-05：库区维度端点（只返回 zoneSummary + summary + caliber + updatedAt）。 */
    public Map<String, Object> locationUtilizationByZone(Long warehouseId) {
        Map<String, Object> base = locationUtilization(warehouseId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> zones = (List<Map<String, Object>>) base.get("zoneSummary");
        @SuppressWarnings("unchecked")
        Map<String, Object> locSummary = (Map<String, Object>) base.get("summary");
        BigDecimal capacitySum = BigDecimal.ZERO;
        BigDecimal onHandSum = BigDecimal.ZERO;
        int locationCount = 0, usedCount = 0, fullCount = 0, idleCount = 0, noCapacityCount = 0;
        for (Map<String, Object> z : zones) {
            capacitySum = capacitySum.add(dec(z.get("capacitySum")));
            onHandSum = onHandSum.add(dec(z.get("onHandSum")));
            locationCount += intOf(z.get("locationCount"));
            usedCount += intOf(z.get("usedCount"));
            fullCount += intOf(z.get("fullCount"));
            idleCount += intOf(z.get("idleCount"));
            noCapacityCount += intOf(z.get("noCapacityCount"));
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("zoneCount", zones.size());
        summary.put("locationCount", locationCount);
        summary.put("usedCount", usedCount);
        summary.put("idleCount", idleCount);
        summary.put("fullCount", fullCount);
        summary.put("noCapacityCount", noCapacityCount);
        summary.put("capacitySum", capacitySum);
        summary.put("onHandSum", onHandSum);
        summary.put("avgUtilizationRate", capacitySum.signum() > 0
                ? onHandSum.divide(capacitySum, 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("avgLocationUtilizationRate", locSummary.get("avgUtilizationRate"));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "库区利用率=库区在库量合计/库区容量合计；容量未配置库位(max_capacity<=0)不计入分母，"
                + "单列 noCapacityCount；平均利用率=总在库量/总容量");
        out.put("total", zones.size());
        out.put("summary", summary);
        out.put("zoneSummary", zones);
        out.put("rows", zones);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 按 wms_zone 聚合库位明细；包含 0 库位的库区。 */
    private List<Map<String, Object>> buildZoneSummary(Long warehouseId, List<Map<String, Object>> locRows) {
        List<Map<String, Object>> zones = jdbcTemplate.queryForList(
                "SELECT id, zone_code, zone_name FROM wms_zone WHERE deleted=0 "
                        + "AND (? IS NULL OR warehouse_id=?) ORDER BY warehouse_id, id",
                warehouseId, warehouseId);
        Map<Long, List<Map<String, Object>>> byZone = new LinkedHashMap<>();
        for (Map<String, Object> r : locRows) {
            if (r.get("zoneId") == null) {
                continue;
            }
            byZone.computeIfAbsent(Long.valueOf(String.valueOf(r.get("zoneId"))), k -> new ArrayList<>()).add(r);
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> z : zones) {
            Long zoneId = ((Number) z.get("id")).longValue();
            List<Map<String, Object>> rows = byZone.getOrDefault(zoneId, List.of());
            int usedCount = 0, fullCount = 0, noCapacityCount = 0;
            BigDecimal capacitySum = BigDecimal.ZERO, onHandSum = BigDecimal.ZERO;
            for (Map<String, Object> r : rows) {
                BigDecimal onHand = dec(r.get("onHand"));
                BigDecimal cap = dec(r.get("maxCapacity"));
                String status = String.valueOf(r.get("status"));
                if (cap.signum() <= 0) {
                    noCapacityCount++;
                } else {
                    capacitySum = capacitySum.add(cap);
                }
                onHandSum = onHandSum.add(onHand);
                if (onHand.signum() > 0) usedCount++;
                if ("FULL".equals(status)) fullCount++;
            }
            // 与库位级 summary 同口径：idleCount = 总库位 - 在库库位（含 NO_CAPACITY 空库位），
            // 再用 noCapacityCount 单列容量未配置数；否则 NO_CAPACITY 行会让 used+idle < locationCount
            int idleCount = rows.size() - usedCount;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("zoneId", String.valueOf(zoneId));
            item.put("zoneCode", z.get("zone_code"));
            item.put("zoneName", z.get("zone_name"));
            item.put("locationCount", rows.size());
            item.put("usedCount", usedCount);
            item.put("fullCount", fullCount);
            item.put("idleCount", idleCount);
            item.put("noCapacityCount", noCapacityCount);
            item.put("capacitySum", capacitySum);
            item.put("onHandSum", onHandSum);
            item.put("utilizationRate", capacitySum.signum() > 0
                    ? onHandSum.divide(capacitySum, 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
            out.add(item);
        }
        return out;
    }

    /** 缺货报表：未完成出库单的待发明细需求量 vs 当前可用库存，缺口>0 即缺货。 */
    public Map<String, Object> shortage(Long warehouseId, Long skuId) {
        List<Map<String, Object>> demand = jdbcTemplate.queryForList(
                "SELECT o.warehouse_id, oi.sku_id, COUNT(DISTINCT o.id) AS order_count, "
                        + "COALESCE(SUM(oi.order_qty - oi.shipped_qty),0) AS demand_qty "
                        + "FROM wms_outbound_order_item oi JOIN wms_outbound_order o ON o.id = oi.order_id "
                        + "WHERE oi.deleted=0 AND o.deleted=0 AND o.status NOT IN ('SHIPPED','CANCELLED') "
                        + "AND oi.order_qty > oi.shipped_qty "
                        + "AND (? IS NULL OR o.warehouse_id=?) AND (? IS NULL OR oi.sku_id=?) "
                        + "GROUP BY o.warehouse_id, oi.sku_id",
                warehouseId, warehouseId, skuId, skuId);
        List<Map<String, Object>> availRows = invQuery.query(
                "SELECT warehouse_id, sku_id, COALESCE(SUM(qty_available),0) AS available "
                        + "FROM wms_inventory WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) "
                        + "AND (? IS NULL OR sku_id=?) GROUP BY warehouse_id, sku_id",
                warehouseId, warehouseId, skuId, skuId);
        Map<String, BigDecimal> avail = new LinkedHashMap<>();
        for (Map<String, Object> r : availRows) {
            avail.put(r.get("warehouse_id") + ":" + r.get("sku_id"), dec(r.get("available")));
        }
        Map<Long, Map<String, Object>> skus = new LinkedHashMap<>();
        if (!demand.isEmpty()) {
            List<Object> ids = new ArrayList<>();
            for (Map<String, Object> r : demand) ids.add(r.get("sku_id"));
            String in = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
            for (Map<String, Object> s : jdbcTemplate.queryForList(
                    "SELECT id, sku_code, sku_name FROM wms_sku WHERE id IN (" + in + ")", ids.toArray())) {
                skus.put(((Number) s.get("id")).longValue(), s);
            }
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalShortage = BigDecimal.ZERO;
        for (Map<String, Object> d : demand) {
            Long wh = ((Number) d.get("warehouse_id")).longValue();
            Long sk = ((Number) d.get("sku_id")).longValue();
            BigDecimal demandQty = dec(d.get("demand_qty"));
            BigDecimal available = avail.getOrDefault(wh + ":" + sk, BigDecimal.ZERO);
            BigDecimal gap = demandQty.subtract(available);
            if (gap.signum() <= 0) continue;
            Map<String, Object> sku = skus.get(sk);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("warehouseId", String.valueOf(wh));
            row.put("skuId", String.valueOf(sk));
            row.put("skuCode", sku == null ? "" : sku.get("sku_code"));
            row.put("skuName", sku == null ? "" : sku.get("sku_name"));
            row.put("orderCount", intOf(d.get("order_count")));
            row.put("demandQty", demandQty);
            row.put("availableQty", available);
            row.put("shortageQty", gap);
            row.put("shortageRate", demandQty.signum() > 0
                    ? gap.divide(demandQty, 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
            rows.add(row);
            totalShortage = totalShortage.add(gap);
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> dec(r.get("shortageQty"))).reversed());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("shortageSkuCount", rows.size());
        summary.put("totalShortageQty", totalShortage);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "需求=未完结出库单（非 SHIPPED/CANCELLED）order_qty-shipped_qty 按仓×SKU 汇总；"
                + "可用=wms_inventory.qty_available 汇总；缺口=需求-可用（>0 列出）");
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 异常报表：按异常类型汇总总数/未处理/处理中/已关闭与平均关闭时长。 */
    public Map<String, Object> exceptionReport(Long warehouseId, String from, String to) {
        String fromTime = dayStart(from);
        String toTime = dayEndExclusive(to);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT exception_type, COUNT(*) AS total, "
                        + "COALESCE(SUM(CASE WHEN status='OPEN' THEN 1 ELSE 0 END),0) AS open_count, "
                        + "COALESCE(SUM(CASE WHEN status IN ('ASSIGNED','IN_APPROVAL','RESOLVED') THEN 1 ELSE 0 END),0) AS handling_count, "
                        + "COALESCE(SUM(CASE WHEN status='CLOSED' THEN 1 ELSE 0 END),0) AS closed_count, "
                        + "COALESCE(SUM(CASE WHEN status<>'CLOSED' AND priority>=2 THEN 1 ELSE 0 END),0) AS urgent_open_count, "
                        + "ROUND(AVG(CASE WHEN status='CLOSED' AND closed_at IS NOT NULL "
                        + "THEN TIMESTAMPDIFF(MINUTE, create_time, closed_at)/60 END),2) AS avg_close_hours "
                        + "FROM wms_exception_order WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) "
                        + "AND (? IS NULL OR create_time >= ?) AND (? IS NULL OR create_time < ?) "
                        + "GROUP BY exception_type ORDER BY total DESC",
                warehouseId, warehouseId, fromTime, fromTime, toTime, toTime)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("exceptionType", r.get("exception_type"));
            row.put("exceptionTypeLabel", labelExceptionType(r.get("exception_type")));
            row.put("total", intOf(r.get("total")));
            row.put("openCount", intOf(r.get("open_count")));
            row.put("handlingCount", intOf(r.get("handling_count")));
            row.put("closedCount", intOf(r.get("closed_count")));
            row.put("urgentOpenCount", intOf(r.get("urgent_open_count")));
            row.put("avgCloseHours", r.get("avg_close_hours") == null ? BigDecimal.ZERO : dec(r.get("avg_close_hours")));
            rows.add(row);
        }
        int total = 0, open = 0, handling = 0, closed = 0;
        BigDecimal weightedHours = BigDecimal.ZERO;
        for (Map<String, Object> row : rows) {
            total += intOf(row.get("total"));
            open += intOf(row.get("openCount"));
            handling += intOf(row.get("handlingCount"));
            closed += intOf(row.get("closedCount"));
            weightedHours = weightedHours.add(dec(row.get("avgCloseHours")).multiply(dec(row.get("closedCount"))));
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", total);
        summary.put("openCount", open);
        summary.put("handlingCount", handling);
        summary.put("closedCount", closed);
        summary.put("closeRate", total > 0 ? BigDecimal.valueOf(closed)
                .divide(BigDecimal.valueOf(total), 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("avgCloseHours", closed > 0 ? weightedHours.divide(BigDecimal.valueOf(closed), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_exception_order（deleted=0）按 exception_type 汇总；处理中=ASSIGNED/IN_APPROVAL/RESOLVED；"
                + "紧急=priority>=2 且未关闭");
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 盘点报表：各盘点单的明细行数、账面/实盘合计与盈亏数量。 */
    public Map<String, Object> stocktakeReport(Long warehouseId, String from, String to) {
        return stocktakeReport(warehouseId, from, to, null);
    }

    /**
     * V8.2：盘点报表加可选维度 {@code dimension}，不改既有字段语义。
     *
     * <p>{@code dimension=REASON} 时额外返回 {@code reasonDistribution}（原因分布，合计等于差异条数）
     * 与 {@code reasonTotals}；不论是否给维度都新增 {@code summary.diffRate}（差异率=|盈亏差|/账面量，新增字段）。
     * 既有 {@code total/summary/rows/updatedAt/caliber} 字段含义与取值不变。
     */
    public Map<String, Object> stocktakeReport(Long warehouseId, String from, String to, String dimension) {
        String fromTime = dayStart(from);
        String toTime = dayEndExclusive(to);
        List<Map<String, Object>> raw = invQuery.query(
                "SELECT o.id AS stocktakeId, o.stocktake_no AS stocktakeNo, o.warehouse_id AS warehouseId, "
                        + "o.stocktake_type AS stocktakeType, o.status AS status, o.confirmed_at AS confirmedAt, "
                        + "COUNT(i.id) AS itemCount, "
                        + "COALESCE(SUM(CASE WHEN i.counted_qty IS NOT NULL THEN 1 ELSE 0 END),0) AS countedCount, "
                        + "COALESCE(SUM(i.system_qty),0) AS systemQty, "
                        + "COALESCE(SUM(CASE WHEN i.counted_qty IS NOT NULL THEN i.counted_qty ELSE 0 END),0) AS countedQty, "
                        + "COALESCE(SUM(CASE WHEN i.counted_qty IS NOT NULL AND i.diff_qty > 0 THEN i.diff_qty ELSE 0 END),0) AS profitQty, "
                        + "COALESCE(SUM(CASE WHEN i.counted_qty IS NOT NULL AND i.diff_qty < 0 THEN -i.diff_qty ELSE 0 END),0) AS lossQty, "
                        + "COALESCE(SUM(CASE WHEN i.counted_qty IS NOT NULL THEN i.diff_qty ELSE 0 END),0) AS diffQty "
                        + "FROM wms_stocktake_order o LEFT JOIN wms_stocktake_item i "
                        + "ON i.stocktake_id = o.id AND i.deleted = 0 "
                        + "WHERE o.deleted=0 AND (? IS NULL OR o.warehouse_id=?) "
                        + "AND (? IS NULL OR o.created_at >= ?) AND (? IS NULL OR o.created_at < ?) "
                        + "GROUP BY o.id, o.stocktake_no, o.warehouse_id, o.stocktake_type, o.status, o.confirmed_at "
                        + "ORDER BY o.id DESC",
                warehouseId, warehouseId, fromTime, fromTime, toTime, toTime);
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal profit = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        BigDecimal systemQtyTotal = BigDecimal.ZERO;
        int confirmed = 0;
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("stocktakeId", String.valueOf(r.get("stocktakeId")));
            row.put("stocktakeNo", r.get("stocktakeNo"));
            row.put("warehouseId", r.get("warehouseId") == null ? null : String.valueOf(r.get("warehouseId")));
            row.put("stocktakeType", r.get("stocktakeType"));
            row.put("stocktakeTypeLabel", labelStocktakeType(r.get("stocktakeType")));
            row.put("status", r.get("status"));
            row.put("statusLabel", labelStocktakeStatus(r.get("status")));
            row.put("itemCount", intOf(r.get("itemCount")));
            row.put("countedCount", intOf(r.get("countedCount")));
            row.put("systemQty", dec(r.get("systemQty")));
            row.put("countedQty", dec(r.get("countedQty")));
            row.put("profitQty", dec(r.get("profitQty")));
            row.put("lossQty", dec(r.get("lossQty")));
            row.put("diffQty", dec(r.get("diffQty")));
            row.put("confirmedAt", r.get("confirmedAt") == null ? null : String.valueOf(r.get("confirmedAt")));
            rows.add(row);
            profit = profit.add(dec(r.get("profitQty")));
            loss = loss.add(dec(r.get("lossQty")));
            systemQtyTotal = systemQtyTotal.add(dec(r.get("systemQty")));
            if ("CONFIRMED".equals(String.valueOf(r.get("status")))) confirmed++;
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("stocktakeCount", rows.size());
        summary.put("confirmedCount", confirmed);
        summary.put("profitQty", profit);
        summary.put("lossQty", loss);
        summary.put("netDiffQty", profit.subtract(loss));
        // V8.2 新增字段（不改既有字段语义）：差异率 = |盘盈|+|盘亏| / 账面量
        summary.put("diffRate", systemQtyTotal.signum() == 0 ? BigDecimal.ZERO
                : profit.add(loss).divide(systemQtyTotal, 6, RoundingMode.HALF_UP));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_stocktake_order 左连 wms_stocktake_item；盘盈=SUM(diff_qty>0)，盘亏=SUM(-diff_qty<0 即 diff_qty<0)；"
                + "diff_qty=counted_qty-system_qty（生成列）；未录实盘（counted_qty IS NULL）的明细不计盈亏");
        out.put("total", rows.size());
        out.put("summary", summary);
        out.put("rows", rows);
        // V8.2：可选维度，默认（不传 dimension）不追加任何字段，保持既有返回结构
        if (dimension != null && "REASON".equalsIgnoreCase(dimension.trim())) {
            out.putAll(stocktakeDiffDimension(warehouseId, fromTime, toTime));
        }
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /**
     * V8.2：盘点差异的原因分布维度（只读，来自 wms_stocktake_diff + wms_stocktake_diff_reason）。
     *
     * <p>口径：一条差异行算一条，因此 {@code reasonTotals.diffCount} 与差异条数（不含 VOID）一致；
     * 未打原因码的差异归入 {@code UNSET}，不会被隐藏掉，也不改既有盘点报表口径。
     */
    private Map<String, Object> stocktakeDiffDimension(Long warehouseId, String fromTime, String toTime) {
        List<Map<String, Object>> raw = new ArrayList<>();
        try {
            raw = jdbcTemplate.queryForList(
                    "SELECT COALESCE(d.reason_code, 'UNSET') AS reasonCode, "
                            + "MAX(r.reason_name) AS reasonName, COUNT(*) AS diffCount, "
                            + "COALESCE(SUM(CASE WHEN d.diff_qty > 0 THEN d.diff_qty ELSE 0 END), 0) AS profitQty, "
                            + "COALESCE(SUM(CASE WHEN d.diff_qty < 0 THEN -d.diff_qty ELSE 0 END), 0) AS lossQty, "
                            + "COALESCE(SUM(d.diff_qty), 0) AS netQty, "
                            + "COALESCE(SUM(CASE WHEN d.approval_status = '2' THEN 1 ELSE 0 END), 0) AS approvedCount, "
                            + "COALESCE(SUM(CASE WHEN d.approval_status = '3' THEN 1 ELSE 0 END), 0) AS rejectedCount, "
                            + "COALESCE(SUM(CASE WHEN d.approval_status IN ('0','1') THEN 1 ELSE 0 END), 0) AS pendingCount "
                            + "FROM wms_stocktake_diff d "
                            + "JOIN wms_inventory.wms_stocktake_order o ON o.id = d.stocktake_id AND o.deleted = 0 "
                            + "LEFT JOIN wms_stocktake_diff_reason r ON r.reason_code = d.reason_code AND r.deleted = 0 "
                            + "WHERE d.deleted = 0 AND d.diff_status <> 'VOID' "
                            + "AND (? IS NULL OR d.warehouse_id = ?) "
                            + "AND (? IS NULL OR o.created_at >= ?) AND (? IS NULL OR o.created_at < ?) "
                            + "GROUP BY COALESCE(d.reason_code, 'UNSET') ORDER BY diffCount DESC",
                    warehouseId, warehouseId, fromTime, fromTime, toTime, toTime);
        } catch (RuntimeException e) {
            // V8.2 迁移未执行（表不存在）时不影响既有报表：不追加原因分布
            return Map.of();
        }
        List<Map<String, Object>> reasonRows = new ArrayList<>();
        int diffTotal = 0;
        BigDecimal profit = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            String code = String.valueOf(r.get("reasonCode"));
            row.put("reasonCode", code);
            row.put("reasonName", r.get("reasonName") == null ? ("UNSET".equals(code) ? "未打原因码" : code)
                    : r.get("reasonName"));
            row.put("diffCount", intOf(r.get("diffCount")));
            row.put("profitQty", dec(r.get("profitQty")));
            row.put("lossQty", dec(r.get("lossQty")));
            row.put("netQty", dec(r.get("netQty")));
            row.put("approvedCount", intOf(r.get("approvedCount")));
            row.put("rejectedCount", intOf(r.get("rejectedCount")));
            row.put("pendingCount", intOf(r.get("pendingCount")));
            reasonRows.add(row);
            diffTotal += intOf(r.get("diffCount"));
            profit = profit.add(dec(r.get("profitQty")));
            loss = loss.add(dec(r.get("lossQty")));
        }
        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("diffCount", diffTotal);
        totals.put("profitQty", profit);
        totals.put("lossQty", loss);
        totals.put("netQty", profit.subtract(loss));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dimension", "REASON");
        out.put("reasonDistribution", reasonRows);
        out.put("reasonTotals", totals);
        out.put("reasonCaliber", "wms_stocktake_diff（diff_status<>'VOID'）按 reason_code 汇总，一条差异算一条；"
                + "UNSET=未打原因码；approvedCount/rejectedCount/pendingCount 为审核分布");
        return out;
    }

    // ------------------------------------------------------------------ F-12 看板

    /** 库存看板：在库/可用/冻结/临期分布（按仓 + 效期分桶）。 */
    public Map<String, Object> dashboardInventory(Long warehouseId) {
        List<Map<String, Object>> byWh = invQuery.query(
                "SELECT warehouse_id, COALESCE(SUM(qty_on_hand),0) AS on_hand, COALESCE(SUM(qty_allocated),0) AS allocated, "
                        + "COALESCE(SUM(qty_locked),0) AS locked, COALESCE(SUM(qty_available),0) AS available, "
                        + "COUNT(*) AS batch_count, COUNT(DISTINCT sku_id) AS sku_count, COUNT(DISTINCT location_id) AS location_count "
                        + "FROM wms_inventory WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) GROUP BY warehouse_id ORDER BY on_hand DESC",
                warehouseId, warehouseId);
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal onHand = BigDecimal.ZERO, allocated = BigDecimal.ZERO, locked = BigDecimal.ZERO,
                available = BigDecimal.ZERO;
        int batchCount = 0;
        java.util.Set<Object> skus = new java.util.HashSet<>();
        java.util.Set<Object> locs = new java.util.HashSet<>();
        int totalSkuCount = 0, totalLocCount = 0;
        for (Map<String, Object> r : byWh) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("warehouseId", String.valueOf(r.get("warehouse_id")));
            row.put("onHand", dec(r.get("on_hand")));
            row.put("allocated", dec(r.get("allocated")));
            row.put("locked", dec(r.get("locked")));
            row.put("available", dec(r.get("available")));
            row.put("batchCount", intOf(r.get("batch_count")));
            row.put("skuCount", intOf(r.get("sku_count")));
            row.put("locationCount", intOf(r.get("location_count")));
            rows.add(row);
            onHand = onHand.add(dec(r.get("on_hand")));
            allocated = allocated.add(dec(r.get("allocated")));
            locked = locked.add(dec(r.get("locked")));
            available = available.add(dec(r.get("available")));
            batchCount += intOf(r.get("batch_count"));
            totalSkuCount += intOf(r.get("sku_count"));
            totalLocCount += intOf(r.get("location_count"));
        }
        Map<String, Object> expiry = new LinkedHashMap<>();
        List<Map<String, Object>> exp = invQuery.query(
                "SELECT COALESCE(SUM(CASE WHEN expiry_date IS NOT NULL AND expiry_date < CURDATE() AND qty_on_hand>0 THEN qty_on_hand ELSE 0 END),0) AS expired, "
                        + "COALESCE(SUM(CASE WHEN expiry_date IS NOT NULL AND expiry_date >= CURDATE() AND expiry_date <= DATE_ADD(CURDATE(), INTERVAL 30 DAY) AND qty_on_hand>0 THEN qty_on_hand ELSE 0 END),0) AS expiring30, "
                        + "COALESCE(SUM(CASE WHEN expiry_date IS NOT NULL AND expiry_date > DATE_ADD(CURDATE(), INTERVAL 30 DAY) AND expiry_date <= DATE_ADD(CURDATE(), INTERVAL 90 DAY) AND qty_on_hand>0 THEN qty_on_hand ELSE 0 END),0) AS expiring90, "
                        + "COALESCE(SUM(CASE WHEN expiry_date IS NULL AND qty_on_hand>0 THEN qty_on_hand ELSE 0 END),0) AS noExpiry "
                        + "FROM wms_inventory WHERE deleted=0 AND (? IS NULL OR warehouse_id=?)",
                warehouseId, warehouseId);
        Map<String, Object> e = exp.isEmpty() ? Map.of() : exp.get(0);
        expiry.put("expiredQty", dec(e.get("expired")));
        expiry.put("expiring30Qty", dec(e.get("expiring30")));
        expiry.put("expiring90Qty", dec(e.get("expiring90")));
        expiry.put("noExpiryQty", dec(e.get("noExpiry")));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("onHand", onHand);
        summary.put("allocated", allocated);
        summary.put("locked", locked);
        summary.put("available", available);
        summary.put("batchCount", batchCount);
        summary.put("skuCount", totalSkuCount);
        summary.put("locationCount", totalLocCount);
        summary.put("expiredQty", expiry.get("expiredQty"));
        summary.put("expiring30Qty", expiry.get("expiring30Qty"));
        summary.put("expiring90Qty", expiry.get("expiring90Qty"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_inventory 实时聚合；临期按 expiry_date 分桶（已过期/30天内/90天内/无批次效期）");
        out.put("summary", summary);
        out.put("expiry", expiry);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 作业进度看板：波次与任务完成率（波次/任务池/拣货任务三套状态分布 + 各波次进度）。 */
    public Map<String, Object> dashboardProgress(Long warehouseId) {
        Map<String, Object> waveStatus = countBy("SELECT status, COUNT(*) AS cnt FROM wms_wave WHERE deleted=0 "
                + "AND (? IS NULL OR warehouse_id=?) GROUP BY status", warehouseId, warehouseId);
        Map<String, Object> taskStatus = countBy("SELECT status, COUNT(*) AS cnt FROM wms_task_pool WHERE deleted=0 "
                + "AND (? IS NULL OR warehouse_id=?) GROUP BY status", warehouseId, warehouseId);
        Map<String, Object> pickStatus = countBy("SELECT t.status, COUNT(*) AS cnt FROM wms_pick_task t "
                + "LEFT JOIN wms_outbound_order o ON o.id = t.order_id AND o.deleted = 0 "
                + "WHERE t.deleted=0 AND (? IS NULL OR o.warehouse_id=?) GROUP BY t.status", warehouseId, warehouseId);
        int waveTotal = sum(waveStatus);
        int waveDone = intOf(waveStatus.get("DONE"));
        int taskTotal = sum(taskStatus);
        int taskDone = intOf(taskStatus.get("DONE"));
        int pickTotal = sum(pickStatus);
        int pickDone = intOf(pickStatus.get("DONE"));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT w.wave_no AS waveNo, w.warehouse_id AS warehouseId, w.status AS status, w.order_count AS orderCount, "
                        + "COUNT(t.id) AS taskCount, COALESCE(SUM(CASE WHEN t.status='DONE' THEN 1 ELSE 0 END),0) AS doneCount "
                        + "FROM wms_wave w LEFT JOIN wms_pick_task t ON t.wave_no = w.wave_no AND t.deleted = 0 "
                        + "WHERE w.deleted=0 AND (? IS NULL OR w.warehouse_id=?) "
                        + "GROUP BY w.id, w.wave_no, w.warehouse_id, w.status, w.order_count ORDER BY w.id DESC LIMIT 50",
                warehouseId, warehouseId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("waveNo", r.get("waveNo"));
            row.put("warehouseId", r.get("warehouseId") == null ? null : String.valueOf(r.get("warehouseId")));
            row.put("status", r.get("status"));
            row.put("orderCount", intOf(r.get("orderCount")));
            row.put("taskCount", intOf(r.get("taskCount")));
            row.put("doneCount", intOf(r.get("doneCount")));
            row.put("progressRate", intOf(r.get("taskCount")) > 0
                    ? BigDecimal.valueOf(intOf(r.get("doneCount")))
                    .divide(BigDecimal.valueOf(intOf(r.get("taskCount"))), 4, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO);
            rows.add(row);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("waveTotal", waveTotal);
        summary.put("waveDone", waveDone);
        summary.put("waveCompletionRate", waveTotal > 0
                ? BigDecimal.valueOf(waveDone).divide(BigDecimal.valueOf(waveTotal), 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("taskTotal", taskTotal);
        summary.put("taskDone", taskDone);
        summary.put("taskCompletionRate", taskTotal > 0
                ? BigDecimal.valueOf(taskDone).divide(BigDecimal.valueOf(taskTotal), 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("poolCount", intOf(taskStatus.get("POOL")));
        summary.put("doingCount", intOf(taskStatus.get("ASSIGNED")) + intOf(taskStatus.get("DOING")));
        summary.put("pickTotal", pickTotal);
        summary.put("pickDone", pickDone);
        summary.put("pickCompletionRate", pickTotal > 0
                ? BigDecimal.valueOf(pickDone).divide(BigDecimal.valueOf(pickTotal), 4, RoundingMode.HALF_UP) : BigDecimal.ZERO);
        summary.put("byWaveStatus", waveStatus);
        summary.put("byTaskStatus", taskStatus);
        summary.put("byPickStatus", pickStatus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_wave / wms_task_pool / wms_pick_task（deleted=0）按 status 计数；"
                + "波次进度=该 wave_no 下 DONE 拣货任务数/任务总数");
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 入库实时看板：当日按小时吞吐（txn_type 属于入库类且 qty_change>0）。 */
    @SuppressWarnings("unchecked")
    public Map<String, Object> dashboardInbound(Long warehouseId) {
        Map<String, Object> base = hourlyThroughput(warehouseId, true);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_inventory_txn 当日 PUTAWAY/RECEIVE/INBOUND 正向流水按小时聚合");
        out.put("summary", base.get("summary"));
        out.put("rows", base.get("rows"));
        out.put("updatedAt", base.get("updatedAt"));
        return out;
    }

    /** 出库实时看板：当日按小时吞吐（txn_type 属于出库类且 qty_change<0）。 */
    public Map<String, Object> dashboardOutbound(Long warehouseId) {
        Map<String, Object> base = hourlyThroughput(warehouseId, false);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_inventory_txn 当日 PICK/SHIP/OUTBOUND 负向流水按小时聚合");
        out.put("summary", base.get("summary"));
        out.put("rows", base.get("rows"));
        out.put("updatedAt", base.get("updatedAt"));
        return out;
    }

    private Map<String, Object> hourlyThroughput(Long warehouseId, boolean inbound) {
        List<Map<String, Object>> hourly = invQuery.query(
                "SELECT HOUR(created_at) AS h, "
                        + "COALESCE(SUM(CASE WHEN txn_type IN ('PUTAWAY','RECEIVE','INBOUND') AND qty_change>0 THEN qty_change ELSE 0 END),0) AS in_qty, "
                        + "COALESCE(SUM(CASE WHEN txn_type IN ('PUTAWAY','RECEIVE','INBOUND') AND qty_change>0 THEN 1 ELSE 0 END),0) AS in_cnt, "
                        + "COALESCE(SUM(CASE WHEN txn_type IN ('PICK','SHIP','OUTBOUND') AND qty_change<0 THEN -qty_change ELSE 0 END),0) AS out_qty, "
                        + "COALESCE(SUM(CASE WHEN txn_type IN ('PICK','SHIP','OUTBOUND') AND qty_change<0 THEN 1 ELSE 0 END),0) AS out_cnt "
                        + "FROM wms_inventory_txn WHERE deleted=0 "
                        + "AND created_at >= CURDATE() AND created_at < DATE_ADD(CURDATE(), INTERVAL 1 DAY) "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY HOUR(created_at)",
                warehouseId, warehouseId);
        Map<Integer, Map<String, Object>> byHour = new LinkedHashMap<>();
        for (Map<String, Object> r : hourly) {
            byHour.put(intOf(r.get("h")), r);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal totalQty = BigDecimal.ZERO;
        int totalCount = 0;
        int peakHour = 0;
        BigDecimal peakQty = BigDecimal.ZERO;
        for (int h = 0; h < 24; h++) {
            Map<String, Object> r = byHour.get(h);
            BigDecimal qty = r == null ? BigDecimal.ZERO : dec(inbound ? r.get("in_qty") : r.get("out_qty"));
            int cnt = r == null ? 0 : intOf(inbound ? r.get("in_cnt") : r.get("out_cnt"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("hour", h);
            row.put("label", String.format("%02d:00", h));
            row.put("qty", qty);
            row.put("count", cnt);
            rows.add(row);
            totalQty = totalQty.add(qty);
            totalCount += cnt;
            if (qty.compareTo(peakQty) > 0) {
                peakQty = qty;
                peakHour = h;
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalQty", totalQty);
        summary.put("totalCount", totalCount);
        summary.put("peakHour", peakHour);
        summary.put("peakQty", peakQty);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    /** 异常预警看板：未关闭异常 + 未处理预警 + 未读站内通知。 */
    public Map<String, Object> dashboardExceptionAlert(Long warehouseId) {
        Map<String, Object> exStatus = countBy("SELECT status, COUNT(*) AS cnt FROM wms_exception_order "
                + "WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) GROUP BY status", warehouseId, warehouseId);
        Map<String, Object> alertStatus = countBy("SELECT status, COUNT(*) AS cnt FROM wms_alert_event "
                + "WHERE deleted=0 GROUP BY status");
        Map<String, Object> alertLevel = countBy("SELECT level, COUNT(*) AS cnt FROM wms_alert_event "
                + "WHERE deleted=0 AND status<>'CLOSED' GROUP BY level");
        int exTotal = sum(exStatus);
        int exOpen = intOf(exStatus.get("OPEN"));
        int exClosed = intOf(exStatus.get("CLOSED"));
        int exHandling = exTotal - exOpen - exClosed;
        Integer unread = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_notify_message WHERE deleted=0 AND read_flag=0", Integer.class);
        Integer adjustInApproval = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_inventory_adjust WHERE deleted=0 AND approval_status='1'", Integer.class);
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT exception_type, COUNT(*) AS total, "
                        + "COALESCE(SUM(CASE WHEN status<>'CLOSED' THEN 1 ELSE 0 END),0) AS open_count "
                        + "FROM wms_exception_order WHERE deleted=0 AND (? IS NULL OR warehouse_id=?) "
                        + "GROUP BY exception_type ORDER BY open_count DESC, total DESC", warehouseId, warehouseId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("exceptionType", r.get("exception_type"));
            row.put("exceptionTypeLabel", labelExceptionType(r.get("exception_type")));
            row.put("total", intOf(r.get("total")));
            row.put("openCount", intOf(r.get("open_count")));
            rows.add(row);
        }
        List<Map<String, Object>> alerts = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT id, event_no, rule_type, level, title, status, notify_count, last_seen_at "
                        + "FROM wms_alert_event WHERE deleted=0 ORDER BY id DESC LIMIT 20")) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", String.valueOf(r.get("id")));
            row.put("eventNo", r.get("event_no"));
            row.put("ruleType", r.get("rule_type"));
            row.put("level", r.get("level"));
            row.put("title", r.get("title"));
            row.put("status", r.get("status"));
            row.put("notifyCount", intOf(r.get("notify_count")));
            row.put("lastSeenAt", r.get("last_seen_at") == null ? null : String.valueOf(r.get("last_seen_at")));
            alerts.add(row);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("exceptionTotal", exTotal);
        summary.put("openExceptions", exOpen);
        summary.put("handlingExceptions", exHandling);
        summary.put("closedExceptions", exClosed);
        summary.put("adjustInApproval", adjustInApproval == null ? 0 : adjustInApproval);
        summary.put("alertTotal", sum(alertStatus));
        summary.put("openAlerts", intOf(alertStatus.get("OPEN")));
        summary.put("ackAlerts", intOf(alertStatus.get("ACK")));
        summary.put("closedAlerts", intOf(alertStatus.get("CLOSED")));
        summary.put("highOpenAlerts", intOf(alertLevel.get("HIGH")) + intOf(alertLevel.get("CRITICAL")));
        summary.put("unreadNotifies", unread == null ? 0 : unread);
        summary.put("byExceptionStatus", exStatus);
        summary.put("byAlertStatus", alertStatus);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_exception_order（deleted=0）状态计数 + wms_alert_event 状态/等级计数 + wms_notify_message 未读数");
        out.put("summary", summary);
        out.put("rows", rows);
        out.put("alerts", alerts);
        out.put("updatedAt", LocalDateTime.now().withNano(0).toString());
        return out;
    }

    // ------------------------------------------------------------------ helpers

    private Map<String, Object> countBy(String sql, Object... args) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(sql, args)) {
            Object key = r.values().iterator().next();
            Object cnt = r.get("cnt");
            m.put(String.valueOf(key), cnt == null ? 0 : intOf(cnt));
        }
        return m;
    }

    private static int sum(Map<String, Object> statusCounts) {
        int s = 0;
        for (Object v : statusCounts.values()) {
            s += intOf(v);
        }
        return s;
    }

    private static String dayStart(String day) {
        if (day == null || day.isBlank()) {
            return null;
        }
        return normalizeDay(day) + " 00:00:00";
    }

    private static String dayEndExclusive(String day) {
        if (day == null || day.isBlank()) {
            return null;
        }
        return java.time.LocalDate.parse(normalizeDay(day)).plusDays(1) + " 00:00:00";
    }

    private static String normalizeDay(String day) {
        try {
            return java.time.LocalDate.parse(day.trim()).toString();
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "日期格式应为 yyyy-MM-dd：" + day);
        }
    }

    private static BigDecimal dec(Object o) {
        if (o == null) {
            return BigDecimal.ZERO;
        }
        if (o instanceof BigDecimal b) {
            return b;
        }
        return new BigDecimal(String.valueOf(o));
    }

    private static int intOf(Object o) {
        return o == null ? 0 : ((Number) o).intValue();
    }

    /** 报表枚举中文化：保留原英文/数字编码供接口与对账使用，另附 *Label 供页面与 CSV 导出。 */
    private static String labelLocationType(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return switch (s.toUpperCase()) {
            case "STORAGE", "0" -> "存储位";
            case "RECEIVING", "1" -> "收货位";
            case "QUALITY", "2" -> "质检位";
            case "SCRAP", "3" -> "报废位";
            default -> s.isEmpty() ? "未分类" : s;
        };
    }

    private static String labelLocationStatus(String s) {
        return switch (s == null ? "" : s) {
            case "NORMAL" -> "正常";
            case "IDLE" -> "空闲";
            case "FULL" -> "满载";
            case "NO_CAPACITY" -> "未配容量";
            default -> s == null || s.isEmpty() ? "未知" : s;
        };
    }

    private static String labelExceptionType(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return switch (s.toUpperCase()) {
            case "RECEIPT_DIFF" -> "收货差异";
            case "PUTAWAY" -> "上架异常";
            case "PICK" -> "拣货异常";
            case "STOCKTAKE_DIFF", "DIFF" -> "盘点差异";
            case "INVENTORY_ADJUST" -> "库存调整";
            case "OTHER" -> "其他异常";
            default -> s.isEmpty() ? "未分类" : s;
        };
    }

    private static String labelStocktakeType(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return switch (s.toUpperCase()) {
            case "0", "FULL" -> "全盘";
            case "1", "SAMPLE" -> "抽盘";
            case "2", "CYCLE" -> "循环盘点";
            default -> s.isEmpty() ? "未分类" : s;
        };
    }

    private static String labelStocktakeStatus(Object v) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return switch (s.toUpperCase()) {
            case "CREATED", "DRAFT" -> "待盘点";
            case "COUNTING", "IN_PROGRESS" -> "盘点中";
            case "CONFIRMED" -> "已确认";
            case "CANCELLED" -> "已取消";
            default -> s.isEmpty() ? "未知" : s;
        };
    }
}
