package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.dto.biz.CountRequest;
import com.wms_warehouse.dto.biz.StocktakeCreateRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-10：盘点计划 CRUD、周期生成既有盘点单、盲盘/动态冻结与盘点盈亏报表。
 *
 * <p>盘点单与明细仍写 wms_inventory 库，复用 WmsStocktakeBizService.create/freeze/count，
 * 不复制快照与确认调整口径。
 */
@Service
public class V32StocktakePlanService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WmsStocktakeBizService stocktakeBizService;

    @Autowired
    private V32InvQuery invQuery;

    public Map<String, Object> page(Integer pageNum, Integer pageSize, Integer enabled) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (enabled != null) { where.append(" AND enabled=? "); args.add(enabled); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_stocktake_plan" + where,
                Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        return pageOut(jdbcTemplate.queryForList(
                "SELECT * FROM wms_stocktake_plan" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray()), total);
    }

    public Map<String, Object> save(Map<String, Object> body, boolean create) {
        String planNo = requireStr(body, "planNo");
        String name = requireStr(body, "planName");
        String cycle = str(body.get("cycleType"));
        if (cycle == null || cycle.isBlank()) cycle = "WEEKLY";
        Long wh = num(body.get("warehouseId"));
        if (wh == null) wh = 1001L;
        int blind = body.get("blindFlag") == null ? 0 : Integer.valueOf(String.valueOf(body.get("blindFlag")));
        int dynamic = body.get("dynamicFlag") == null ? 0 : Integer.valueOf(String.valueOf(body.get("dynamicFlag")));
        int enabled = body.get("enabled") == null ? 1 : Integer.valueOf(String.valueOf(body.get("enabled")));
        Long id = num(body.get("id"));
        if (create) {
            id = IdWorker.getId();
            jdbcTemplate.update(
                    "INSERT INTO wms_stocktake_plan (id, plan_no, plan_name, warehouse_id, zone_id, cycle_type, "
                            + "cycle_day, blind_flag, dynamic_flag, owner_username, next_run_date, enabled, remark, create_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    id, planNo, name, wh, num(body.get("zoneId")), cycle, num(body.get("cycleDay")),
                    blind, dynamic, str(body.get("ownerUsername")), body.get("nextRunDate"),
                    enabled, str(body.get("remark")), operator());
            return Map.of("id", String.valueOf(id), "planNo", planNo);
        }
        if (id == null) throw new BusinessException(BizCode.FIELD_READONLY, "修改计划需传 id");
        int n = jdbcTemplate.update(
                "UPDATE wms_stocktake_plan SET plan_name=?, warehouse_id=?, zone_id=?, cycle_type=?, cycle_day=?, "
                        + "blind_flag=?, dynamic_flag=?, owner_username=?, next_run_date=?, enabled=?, remark=?, update_by=? "
                        + "WHERE id=? AND deleted=0",
                name, wh, num(body.get("zoneId")), cycle, num(body.get("cycleDay")), blind, dynamic,
                str(body.get("ownerUsername")), body.get("nextRunDate"), enabled, str(body.get("remark")),
                operator(), id);
        if (n != 1) throw new BusinessException(BizCode.NOT_FOUND, "盘点计划不存在：" + id);
        return Map.of("id", String.valueOf(id), "updated", n);
    }

    public Map<String, Object> delete(Long id) {
        int n = jdbcTemplate.update("UPDATE wms_stocktake_plan SET enabled=0, deleted=1, update_by=? WHERE id=? AND deleted=0",
                operator(), id);
        return Map.of("deleted", n);
    }

    /** 按计划生成盘点单：同计划最近未终态盘点单存在则跳过，返回已存在单号。 */
    public Map<String, Object> generate(Long planId, String requestId) {
        List<Map<String, Object>> plans = jdbcTemplate.queryForList(
                "SELECT * FROM wms_stocktake_plan WHERE id=? AND deleted=0 AND enabled=1", planId);
        if (plans.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "盘点计划不存在或已停用：" + planId);
        Map<String, Object> plan = plans.get(0);
        Long lastOrderId = num(plan.get("last_order_id"));
        if (lastOrderId != null) {
            List<Map<String, Object>> existing = invQuery.query(
                    "SELECT stocktake_no, status FROM wms_stocktake_order WHERE id=? AND deleted=0", lastOrderId);
            if (!existing.isEmpty() && !"CONFIRMED".equals(str(existing.get(0).get("status")))
                    && !"CANCELLED".equals(str(existing.get(0).get("status")))) {
                return Map.of("planId", String.valueOf(planId), "orderId", String.valueOf(lastOrderId),
                        "stocktakeNo", str(existing.get(0).get("stocktake_no")), "created", false);
            }
        }
        StocktakeCreateRequest req = new StocktakeCreateRequest();
        req.setWarehouseId(num(plan.get("warehouse_id")));
        req.setZoneId(num(plan.get("zone_id")));
        req.setStocktakeType(blindFlag(plan) ? "BLIND" : "CYCLE");
        req.setRequestId(requestId == null || requestId.isBlank()
                ? "plan:" + planId + ":" + str(plan.get("next_run_date")) : requestId);
        Map<String, Object> created = stocktakeBizService.create(req);
        Long orderId = Long.valueOf(String.valueOf(created.get("stocktakeId")));
        boolean blind = blindFlag(plan);
        boolean dynamic = dynamicFlag(plan);
        // 盲盘需冻结才能录实盘；动态盘点只冻结本次快照涉及的库位/批次，不做全仓冻结
        if (blind || dynamic) {
            stocktakeBizService.freeze(orderId, "plan:" + planId + ":freeze:" + orderId);
        }
        jdbcTemplate.update(
                "UPDATE wms_stocktake_plan SET last_order_id=?, next_run_date=?, update_by=? WHERE id=? AND deleted=0",
                orderId, nextRun(str(plan.get("cycle_type")), plan.get("next_run_date")), operator(), planId);
        Map<String, Object> out = new LinkedHashMap<>(created);
        out.put("planId", String.valueOf(planId));
        out.put("created", true);
        out.put("blindFlag", blind ? 1 : 0);
        out.put("dynamicFlag", dynamic ? 1 : 0);
        return out;
    }

    public Map<String, Object> report(Long planId) {
        List<Map<String, Object>> plans = jdbcTemplate.queryForList(
                "SELECT * FROM wms_stocktake_plan WHERE id=? AND deleted=0", planId);
        if (plans.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "盘点计划不存在：" + planId);
        Long orderId = num(plans.get(0).get("last_order_id"));
        if (orderId == null) return Map.of("planId", String.valueOf(planId), "rows", List.of(), "profitQty", "0", "lossQty", "0");
        List<Map<String, Object>> rows = invQuery.query(
                "SELECT sku_id, location_id, batch_no, system_qty, counted_qty, diff_qty, status "
                        + "FROM wms_stocktake_item WHERE stocktake_id=? AND deleted=0 ORDER BY id", orderId);
        BigDecimal profit = BigDecimal.ZERO;
        BigDecimal loss = BigDecimal.ZERO;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                m.put(k, v != null && ("id".equals(k) || k.endsWith("_id")) ? String.valueOf(v) : v);
            }
            out.add(m);
            // diff_qty 是生成列 ifnull(counted,0)-system_qty，未录实盘的明细会算成负差异，必须排除
            if (r.get("counted_qty") != null && r.get("diff_qty") != null) {
                BigDecimal diff = new BigDecimal(String.valueOf(r.get("diff_qty")));
                if (diff.signum() > 0) profit = profit.add(diff);
                else loss = loss.add(diff.abs());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", String.valueOf(planId));
        result.put("orderId", String.valueOf(orderId));
        result.put("rows", out);
        result.put("profitQty", profit.stripTrailingZeros().toPlainString());
        result.put("lossQty", loss.stripTrailingZeros().toPlainString());
        return result;
    }

    /** PDA 盲盘录实盘：仅更新 wms_stocktake_item.counted_qty（非库存数量），响应不回传账面字段。 */
    public Map<String, Object> blindOrDynamicCount(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Long stocktakeId = num(body.get("stocktakeId"));
        Long skuId = num(body.get("skuId"));
        Long locationId = num(body.get("locationId"));
        String batchNo = str(body.get("batchNo"));
        if (stocktakeId == null || skuId == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "stocktakeId 与 skuId 不能为空");
        }
        List<Map<String, Object>> items = invQuery.query(
                "SELECT id FROM wms_stocktake_item WHERE deleted=0 AND stocktake_id=? AND sku_id=? "
                        + "AND (? IS NULL OR location_id=?) AND (? IS NULL OR batch_no=?) LIMIT 1",
                stocktakeId, skuId, locationId, locationId, batchNo, batchNo);
        if (items.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "盘点明细不存在（SKU/库位/批次不匹配）");
        Long itemId = ((Number) items.get(0).get("id")).longValue();
        CountRequest req = new CountRequest();
        req.setRequestId(requestId);
        req.setCountedQty(new BigDecimal(String.valueOf(body.get("qty"))));
        Map<String, Object> counted = stocktakeBizService.count(itemId, req);
        // 盲盘铁律：响应不含 systemQty / bookQty / diffQty，不是置 0
        Map<String, Object> safe = new LinkedHashMap<>();
        safe.put("itemId", String.valueOf(itemId));
        safe.put("countedQty", counted.get("countedQty"));
        safe.put("status", counted.get("status"));
        return safe;
    }

    private static boolean blindFlag(Map<String, Object> plan) {
        Object v = plan.get("blind_flag");
        return v != null && ((Number) v).intValue() == 1;
    }

    private static boolean dynamicFlag(Map<String, Object> plan) {
        Object v = plan.get("dynamic_flag");
        return v != null && ((Number) v).intValue() == 1;
    }

    private static LocalDate nextRun(String cycle, Object current) {
        LocalDate date = current == null ? LocalDate.now().plusDays(1) : LocalDate.parse(String.valueOf(current));
        return switch (cycle == null ? "WEEKLY" : cycle) {
            case "DAILY" -> date.plusDays(1);
            case "MONTHLY" -> date.plusMonths(1);
            case "ONCE" -> date;
            default -> date.plusWeeks(1);
        };
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String requireStr(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, key + " 不能为空");
        }
        return String.valueOf(v).trim();
    }

    private static Long num(Object o) {
        return o == null ? null : Long.valueOf(String.valueOf(o));
    }

    private static Map<String, Object> pageOut(List<Map<String, Object>> rows, Integer total) {
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                m.put(k, v != null && ("id".equals(k) || k.endsWith("_id")) ? String.valueOf(v) : v);
            }
            records.add(m);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        return out;
    }
}
