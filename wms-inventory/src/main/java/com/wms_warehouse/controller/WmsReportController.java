package com.wms_warehouse.controller;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.entity.WmsInventory;
import com.wms_warehouse.entity.WmsInventoryTxn;
import com.wms_warehouse.mapper.WmsInventoryMapper;
import com.wms_warehouse.mapper.WmsInventoryTxnMapper;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V1.2 F-03 / F-05 只读报表与效期预警。
 *
 * <p>口径约定：所有数字一律从 {@code wms_inventory} 与 {@code wms_inventory_txn} 聚合，
 * 不从单据表拼第二套口径——保证与 V1.1 增量对账「最新流水 qty_after = 账面 qty_on_hand」同源。
 */
@Tag(name = "WMS 报表与效期预警", description = "只读，数据来自库存与流水")
@RestController
@RequestMapping("/wms_inventory/reports")
@DS("inv")
public class WmsReportController {

    @Autowired
    private WmsInventoryMapper inventoryMapper;

    @Autowired
    private WmsInventoryTxnMapper txnMapper;

    @Operation(summary = "收发存汇总（按仓库 × SKU，从流水聚合）")
    @GetMapping("/summary")
    public Result<Map<String, Object>> summary(@RequestParam(value = "warehouseId", required = false) Long warehouseId,
                                               @RequestParam(value = "skuId", required = false) Long skuId,
                                               @RequestParam(value = "from", required = false) LocalDate from,
                                               @RequestParam(value = "to", required = false) LocalDate to) {
        LocalDateTime fromTime = from == null ? LocalDateTime.now().minusDays(30).withHour(0).withMinute(0)
                : from.atStartOfDay();
        LocalDateTime toTime = to == null ? LocalDateTime.now().plusDays(1)
                : to.plusDays(1).atStartOfDay();
        if (toTime.isBefore(fromTime)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "结束日期不能早于开始日期");
        }
        LambdaQueryWrapper<WmsInventoryTxn> q = new LambdaQueryWrapper<WmsInventoryTxn>()
                .ge(WmsInventoryTxn::getCreatedAt, fromTime)
                .lt(WmsInventoryTxn::getCreatedAt, toTime)
                .eq(warehouseId != null, WmsInventoryTxn::getWarehouseId, warehouseId)
                .eq(skuId != null, WmsInventoryTxn::getSkuId, skuId);
        Map<String, Map<String, Object>> groups = new LinkedHashMap<>();
        for (WmsInventoryTxn txn : txnMapper.selectList(q)) {
            String key = txn.getWarehouseId() + ":" + txn.getSkuId();
            Map<String, Object> row = groups.computeIfAbsent(key, k -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("warehouseId", String.valueOf(txn.getWarehouseId()));
                m.put("skuId", String.valueOf(txn.getSkuId()));
                m.put("inQty", BigDecimal.ZERO);
                m.put("outQty", BigDecimal.ZERO);
                m.put("netQty", BigDecimal.ZERO);
                m.put("txnCount", 0);
                return m;
            });
            BigDecimal change = QtyUtils.nz(txn.getQtyChange());
            BigDecimal inQty = (BigDecimal) row.get("inQty");
            BigDecimal outQty = (BigDecimal) row.get("outQty");
            if (change.signum() > 0) {
                row.put("inQty", inQty.add(change));
            } else if (change.signum() < 0) {
                row.put("outQty", outQty.add(change.abs()));
            }
            row.put("netQty", ((BigDecimal) row.get("netQty")).add(change));
            row.put("txnCount", (Integer) row.get("txnCount") + 1);
        }
        List<Map<String, Object>> rows = new ArrayList<>(groups.values());
        for (Map<String, Object> row : rows) {
            Long wh = Long.valueOf((String) row.get("warehouseId"));
            Long sk = Long.valueOf((String) row.get("skuId"));
            BigDecimal onHand = inventoryMapper.selectList(new LambdaQueryWrapper<WmsInventory>()
                            .eq(WmsInventory::getWarehouseId, wh).eq(WmsInventory::getSkuId, sk))
                    .stream().map(i -> QtyUtils.nz(i.getQtyOnHand()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            row.put("onHand", onHand);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", fromTime.toString());
        result.put("to", toTime.toString());
        result.put("caliber", "wms_inventory_txn 流水聚合（与对账同源）");
        result.put("total", rows.size());
        result.put("rows", rows);
        return Result.ok(result);
    }

    @Operation(summary = "库龄分析（按生产日期/创建日期分桶）")
    @GetMapping("/aging")
    public Result<Map<String, Object>> aging(
            @RequestParam(value = "warehouseId", required = false) Long warehouseId) {
        List<WmsInventory> list = inventoryMapper.selectList(new LambdaQueryWrapper<WmsInventory>()
                .eq(warehouseId != null, WmsInventory::getWarehouseId, warehouseId)
                .gt(WmsInventory::getQtyOnHand, BigDecimal.ZERO));
        LocalDate today = LocalDate.now();
        Map<String, Map<String, Object>> buckets = new LinkedHashMap<>();
        for (String name : List.of("0-30天", "31-90天", "91-180天", "181-365天", "365天以上")) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bucket", name);
            m.put("qty", BigDecimal.ZERO);
            m.put("skuCount", 0);
            buckets.put(name, m);
        }
        for (WmsInventory inv : list) {
            LocalDate start = inv.getProductionDate() != null ? inv.getProductionDate()
                    : (inv.getCreateTime() != null ? inv.getCreateTime().toLocalDate() : today);
            long days = Math.max(0, ChronoUnit.DAYS.between(start, today));
            String name = days <= 30 ? "0-30天" : days <= 90 ? "31-90天"
                    : days <= 180 ? "91-180天" : days <= 365 ? "181-365天" : "365天以上";
            Map<String, Object> m = buckets.get(name);
            m.put("qty", ((BigDecimal) m.get("qty")).add(QtyUtils.nz(inv.getQtyOnHand())));
            m.put("skuCount", (Integer) m.get("skuCount") + 1);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", list.size());
        result.put("buckets", new ArrayList<>(buckets.values()));
        return Result.ok(result);
    }

    @Operation(summary = "周转率（期间出库量 / 当前在库量）")
    @GetMapping("/turnover")
    public Result<Map<String, Object>> turnover(@RequestParam(value = "days", defaultValue = "30") int days) {
        requirePositiveDays(days);
        LocalDateTime from = LocalDateTime.now().minusDays(days);
        List<WmsInventoryTxn> txns = txnMapper.selectList(new LambdaQueryWrapper<WmsInventoryTxn>()
                .ge(WmsInventoryTxn::getCreatedAt, from)
                .lt(WmsInventoryTxn::getQtyChange, BigDecimal.ZERO));
        Map<Long, BigDecimal> outBySku = new LinkedHashMap<>();
        for (WmsInventoryTxn txn : txns) {
            outBySku.merge(txn.getSkuId(), txn.getQtyChange().abs(), BigDecimal::add);
        }
        Map<Long, BigDecimal> onHandBySku = new LinkedHashMap<>();
        for (WmsInventory inv : inventoryMapper.selectList(null)) {
            onHandBySku.merge(inv.getSkuId(), QtyUtils.nz(inv.getQtyOnHand()), BigDecimal::add);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Long skuId : onHandBySku.keySet()) {
            BigDecimal onHand = onHandBySku.get(skuId);
            BigDecimal out = outBySku.getOrDefault(skuId, BigDecimal.ZERO);
            BigDecimal rate = onHand.signum() == 0 ? BigDecimal.ZERO
                    : out.divide(onHand, 4, RoundingMode.HALF_UP);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("skuId", String.valueOf(skuId));
            row.put("outQty", out);
            row.put("onHand", onHand);
            row.put("turnoverRate", rate);
            rows.add(row);
        }
        rows.sort(Comparator.comparing((Map<String, Object> r) -> (BigDecimal) r.get("turnoverRate")).reversed());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", days);
        result.put("total", rows.size());
        result.put("rows", rows);
        return Result.ok(result);
    }

    @Operation(summary = "呆滞料（在库 > 0 且近 N 天无出库流水）")
    @GetMapping("/slow-moving")
    public Result<Map<String, Object>> slowMoving(@RequestParam(value = "days", defaultValue = "90") int days) {
        requirePositiveDays(days);
        LocalDateTime from = LocalDateTime.now().minusDays(days);
        List<Long> activeSkus = txnMapper.selectList(new LambdaQueryWrapper<WmsInventoryTxn>()
                        .ge(WmsInventoryTxn::getCreatedAt, from)
                        .lt(WmsInventoryTxn::getQtyChange, BigDecimal.ZERO))
                .stream().map(WmsInventoryTxn::getSkuId).distinct().toList();
        Map<Long, BigDecimal> onHandBySku = new LinkedHashMap<>();
        for (WmsInventory inv : inventoryMapper.selectList(null)) {
            onHandBySku.merge(inv.getSkuId(), QtyUtils.nz(inv.getQtyOnHand()), BigDecimal::add);
        }
        List<Map<String, Object>> rows = new ArrayList<>();
        onHandBySku.forEach((skuId, onHand) -> {
            if (onHand.signum() > 0 && !activeSkus.contains(skuId)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("skuId", String.valueOf(skuId));
                row.put("onHand", onHand);
                row.put("idleDays", days);
                rows.add(row);
            }
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", days);
        result.put("total", rows.size());
        result.put("rows", rows);
        return Result.ok(result);
    }

    @Operation(summary = "效期预警（按 expiry_date 与 idx_expiry）")
    @GetMapping("/expiry-alerts")
    public Result<Map<String, Object>> expiryAlerts(@RequestParam(value = "days", defaultValue = "30") int days) {
        requirePositiveDays(days);
        LocalDate today = LocalDate.now();
        LocalDate deadline = today.plusDays(days);
        List<WmsInventory> list = inventoryMapper.selectList(new LambdaQueryWrapper<WmsInventory>()
                .isNotNull(WmsInventory::getExpiryDate)
                .le(WmsInventory::getExpiryDate, deadline)
                .gt(WmsInventory::getQtyOnHand, BigDecimal.ZERO)
                .orderByAsc(WmsInventory::getExpiryDate));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WmsInventory inv : list) {
            long daysLeft = ChronoUnit.DAYS.between(today, inv.getExpiryDate());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("inventoryId", String.valueOf(inv.getId()));
            row.put("warehouseId", String.valueOf(inv.getWarehouseId()));
            row.put("skuId", String.valueOf(inv.getSkuId()));
            row.put("locationId", String.valueOf(inv.getLocationId()));
            row.put("batchNo", inv.getBatchNo() == null ? "" : inv.getBatchNo());
            row.put("expiryDate", inv.getExpiryDate().toString());
            row.put("daysLeft", daysLeft);
            row.put("status", daysLeft < 0 ? "EXPIRED" : "EXPIRING");
            row.put("qtyOnHand", inv.getQtyOnHand());
            row.put("available", QtyUtils.nz(inv.getQtyOnHand())
                    .subtract(QtyUtils.nz(inv.getQtyAllocated()))
                    .subtract(QtyUtils.nz(inv.getQtyLocked())));
            rows.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("days", days);
        result.put("total", rows.size());
        result.put("rows", rows);
        return Result.ok(result);
    }

    private static void requirePositiveDays(int days) {
        if (days <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "天数必须为正整数");
        }
    }
}
