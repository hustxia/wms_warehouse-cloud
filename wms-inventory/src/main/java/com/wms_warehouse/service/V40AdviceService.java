package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V4.0 F-06：库位策略与智能上架/补货建议（只给建议由人确认，绝不自动改库存）。
 */
@DS("master")
@Service
public class V40AdviceService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    public Map<String, Object> generate(Map<String, Object> body) {
        Long ownerId = body.get("ownerId") == null ? null : Long.valueOf(String.valueOf(body.get("ownerId")));
        Long warehouseId = body.get("warehouseId") == null ? null : Long.valueOf(String.valueOf(body.get("warehouseId")));
        Long skuId = body.get("skuId") == null ? null : Long.valueOf(String.valueOf(body.get("skuId")));
        BigDecimal qty = body.get("qty") == null ? BigDecimal.ONE : new BigDecimal(String.valueOf(body.get("qty")));
        if (ownerId == null || warehouseId == null || skuId == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/warehouseId/skuId 必填且 qty>0");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String type = body.get("adviceType") == null ? "PUTAWAY" : String.valueOf(body.get("adviceType"));
        if (!List.of("PUTAWAY", "REPLENISH").contains(type)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "adviceType 仅支持 PUTAWAY/REPLENISH");
        }
        // 选空闲容量最大的正常库位；不写库存
        List<Map<String, Object>> candidates = jdbcTemplate.queryForList("""
                SELECT l.id, l.location_code, l.max_capacity,
                       COALESCE((SELECT SUM(i.qty_on_hand) FROM wms_inventory.wms_inventory i
                                 WHERE i.location_id = l.id AND i.deleted = 0), 0) AS used
                FROM wms_location l
                WHERE l.deleted = 0 AND l.warehouse_id = ? AND l.status = 1
                  AND l.max_capacity > 0
                ORDER BY (l.max_capacity - COALESCE((SELECT SUM(i.qty_on_hand) FROM wms_inventory.wms_inventory i
                                 WHERE i.location_id = l.id AND i.deleted = 0), 0)) DESC, l.id ASC
                LIMIT 1
                """, warehouseId);
        if (candidates.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "无可用推荐库位");
        }
        Long suggested = Long.valueOf(String.valueOf(candidates.get(0).get("id")));
        String adviceNo = "ADVICE-" + System.nanoTime();
        jdbcTemplate.update("""
                INSERT INTO wms_putaway_advice
                    (advice_no, advice_type, owner_id, warehouse_id, sku_id, qty, from_location_id,
                     suggested_location_id, status, create_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'SUGGESTED', ?)
                """, adviceNo, type, ownerId, warehouseId, skuId, qty,
                body.get("fromLocationId") == null ? null : Long.valueOf(String.valueOf(body.get("fromLocationId"))),
                suggested, UserContext.getUsername() == null ? "system" : UserContext.getUsername());
        Long id = jdbcTemplate.queryForObject("SELECT id FROM wms_putaway_advice WHERE advice_no=?", Long.class, adviceNo);
        return Map.of("id", String.valueOf(id), "adviceNo", adviceNo, "adviceType", type,
                "suggestedLocationId", String.valueOf(suggested), "suggestedLocationCode", candidates.get(0).get("location_code"),
                "status", "SUGGESTED", "inventoryChanged", false);
    }

    public Map<String, Object> page(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND owner_id IN (").append(String.join(",", java.util.Collections.nCopies(allowed.size(), "?"))).append(") ");
                args.addAll(allowed);
            }
        } else if (body.get("ownerId") != null) {
            ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(body.get("ownerId"))));
            where.append(" AND owner_id = ? ");
            args.add(Long.valueOf(String.valueOf(body.get("ownerId"))));
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_putaway_advice " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, advice_no, advice_type, owner_id, warehouse_id, sku_id, qty,
                       suggested_location_id, actual_location_id, override_reason, status, confirmed_by, create_time
                FROM wms_putaway_advice """ + where + " ORDER BY id DESC LIMIT ?, ?", pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            for (String k : List.of("id", "owner_id", "warehouse_id", "sku_id", "suggested_location_id", "actual_location_id")) {
                if (r.get(k) != null) r.put(k, String.valueOf(r.get(k)));
            }
        }
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", rows);
    }

    /** 人工确认/覆盖：覆盖必须写原因，不直接改库存 */
    public Map<String, Object> confirm(Long id, Map<String, Object> body) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_putaway_advice WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "建议不存在：" + id);
        }
        Map<String, Object> a = rows.get(0);
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(a.get("owner_id"))));
        if (!"SUGGESTED".equals(String.valueOf(a.get("status")))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "建议已处理，不可重复确认");
        }
        Object actualObj = body.get("actualLocationId");
        Long actual = actualObj == null ? Long.valueOf(String.valueOf(a.get("suggested_location_id")))
                : Long.valueOf(String.valueOf(actualObj));
        Long suggested = Long.valueOf(String.valueOf(a.get("suggested_location_id")));
        boolean overridden = !suggested.equals(actual);
        String reason = body.get("overrideReason") == null ? null : String.valueOf(body.get("overrideReason")).trim();
        if (overridden && (reason == null || reason.isBlank())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "人工覆盖建议库位时必须填写 overrideReason");
        }
        String status = overridden ? "OVERRIDDEN" : "CONFIRMED";
        String by = UserContext.getUsername() == null ? "system" : UserContext.getUsername();
        jdbcTemplate.update("""
                UPDATE wms_putaway_advice SET actual_location_id=?, override_reason=?, status=?,
                       confirmed_by=?, confirmed_at=NOW(), update_time=NOW()
                WHERE id=? AND status='SUGGESTED'
                """, actual, reason, status, by, id);
        return new LinkedHashMap<>(Map.of("id", String.valueOf(id), "status", status,
                "suggestedLocationId", String.valueOf(suggested), "actualLocationId", String.valueOf(actual),
                "overrideReason", reason == null ? "" : reason, "inventoryChanged", false));
    }
}
