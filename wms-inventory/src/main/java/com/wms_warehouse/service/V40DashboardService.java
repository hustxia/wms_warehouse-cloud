package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.ref.RefNameResolver;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V4.0 F-08 / F-01 / F-10：按货主/仓库/SKU 多维看板、货主范围库存查询与可检索审计。
 * 所有指标一律从库存快照与流水聚合，口径与对账同源。
 */
@DS("master")
@Service
public class V40DashboardService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private RefNameResolver refNameResolver;

    public Map<String, Object> ownerDashboard(Map<String, Object> body) {
        List<Object> args = new ArrayList<>();
        List<String> conds = new ArrayList<>(List.of("i.deleted = 0"));
        appendOwnerCond(conds, args, body.get("ownerId"));
        if (body.get("warehouseId") != null) {
            conds.add("i.warehouse_id = ?");
            args.add(Long.valueOf(String.valueOf(body.get("warehouseId"))));
        }
        if (body.get("skuId") != null) {
            conds.add("i.sku_id = ?");
            args.add(Long.valueOf(String.valueOf(body.get("skuId"))));
        }
        String where = String.join(" AND ", conds);

        Map<String, Object> summary = jdbcTemplate.queryForMap("""
                SELECT COALESCE(SUM(i.qty_on_hand),0) AS onHand,
                       COALESCE(SUM(i.qty_allocated),0) AS allocated,
                       COALESCE(SUM(i.qty_locked),0) AS locked,
                       COALESCE(SUM(i.qty_available),0) AS available,
                       COUNT(*) AS skuLocationRows,
                       SUM(CASE WHEN i.expiry_date IS NOT NULL AND DATEDIFF(i.expiry_date, CURDATE()) BETWEEN 0 AND 30
                                THEN i.qty_on_hand ELSE 0 END) AS expiring30,
                       SUM(CASE WHEN i.create_time < DATE_SUB(NOW(), INTERVAL 90 DAY) AND i.qty_on_hand > 0
                                THEN i.qty_on_hand ELSE 0 END) AS slowMoving90
                FROM wms_inventory.wms_inventory i WHERE """ + " " + where, args.toArray());
        // 近 30 天流水绝对量 / 在库量 = 周转倍率（口径同源）
        List<Object> txnArgs = new ArrayList<>(args);
        String txnWhere = where.replace("i.", "t.").replace("expiry_date", "batch_no");
        // 流水表无 expiry_date/create_time 语义差异，单独拼条件
        List<String> txnConds = new ArrayList<>(List.of("t.deleted = 0",
                "t.created_at >= DATE_SUB(NOW(), INTERVAL 30 DAY)"));
        List<Object> tArgs = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                txnConds.add("1 = 0");
            } else {
                txnConds.add("t.owner_id IN (" + String.join(",", java.util.Collections.nCopies(allowed.size(), "?")) + ")");
                tArgs.addAll(allowed);
            }
        } else if (body.get("ownerId") != null) {
            ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(body.get("ownerId"))));
            txnConds.add("t.owner_id = ?");
            tArgs.add(Long.valueOf(String.valueOf(body.get("ownerId"))));
        }
        if (body.get("warehouseId") != null) {
            txnConds.add("t.warehouse_id = ?");
            tArgs.add(Long.valueOf(String.valueOf(body.get("warehouseId"))));
        }
        if (body.get("skuId") != null) {
            txnConds.add("t.sku_id = ?");
            tArgs.add(Long.valueOf(String.valueOf(body.get("skuId"))));
        }
        BigDecimal txn30 = nz(jdbcTemplate.queryForObject(
                "SELECT SUM(ABS(t.qty_change)) FROM wms_inventory.wms_inventory_txn t WHERE "
                        + String.join(" AND ", txnConds), BigDecimal.class, tArgs.toArray()));
        BigDecimal onHand = nz((BigDecimal) summary.get("onHand"));
        BigDecimal turnover = onHand.signum() == 0 ? BigDecimal.ZERO
                : txn30.divide(onHand, 4, java.math.RoundingMode.HALF_UP);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT i.owner_id, i.warehouse_id, i.sku_id,
                       SUM(i.qty_on_hand) AS onHand, SUM(i.qty_allocated) AS allocated,
                       SUM(i.qty_locked) AS locked, SUM(i.qty_available) AS available,
                       SUM(CASE WHEN i.expiry_date IS NOT NULL AND DATEDIFF(i.expiry_date, CURDATE()) BETWEEN 0 AND 30
                                THEN i.qty_on_hand ELSE 0 END) AS expiring30,
                       SUM(CASE WHEN i.create_time < DATE_SUB(NOW(), INTERVAL 90 DAY) AND i.qty_on_hand > 0
                                THEN i.qty_on_hand ELSE 0 END) AS slowMoving90
                FROM wms_inventory.wms_inventory i WHERE """ + " " + where + "\n" + """
                GROUP BY i.owner_id, i.warehouse_id, i.sku_id
                ORDER BY i.owner_id, i.warehouse_id, i.sku_id
                """, args.toArray());
        for (Map<String, Object> r : rows) {
            r.put("ownerId", String.valueOf(r.remove("owner_id")));
            r.put("warehouseId", String.valueOf(r.remove("warehouse_id")));
            r.put("skuId", String.valueOf(r.remove("sku_id")));
        }
        fillRefNames(rows);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "库存快照 + 近30天流水聚合（与对账同源）");
        out.put("summary", summary);
        out.put("turnover30d", turnover);
        out.put("txnQty30d", txn30);
        out.put("inTransit", inTransitQty(body.get("ownerId")));
        out.put("rows", rows);
        out.put("updatedAt", java.time.LocalDateTime.now().toString());
        return out;
    }

    public Map<String, Object> ownerScopePage(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        List<Object> args = new ArrayList<>();
        List<String> conds = new ArrayList<>(List.of("i.deleted = 0"));
        appendOwnerCond(conds, args, body.get("ownerId"));
        if (body.get("warehouseId") != null) {
            conds.add("i.warehouse_id = ?");
            args.add(Long.valueOf(String.valueOf(body.get("warehouseId"))));
        }
        if (body.get("skuId") != null) {
            conds.add("i.sku_id = ?");
            args.add(Long.valueOf(String.valueOf(body.get("skuId"))));
        }
        String where = String.join(" AND ", conds);
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_inventory.wms_inventory i WHERE " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT i.id, i.owner_id, i.warehouse_id, i.location_id, i.sku_id, i.batch_no,
                       i.qty_on_hand, i.qty_allocated, i.qty_locked, i.qty_available, i.expiry_date
                FROM wms_inventory.wms_inventory i WHERE """ + " " + where + " ORDER BY i.id DESC LIMIT ?, ?",
                pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            for (String k : List.of("id", "owner_id", "warehouse_id", "location_id", "sku_id")) {
                if (r.get(k) != null) r.put(k, String.valueOf(r.get(k)));
            }
            r.put("ownerId", r.remove("owner_id"));
            r.put("warehouseId", r.remove("warehouse_id"));
            r.put("locationId", r.remove("location_id"));
            r.put("skuId", r.remove("sku_id"));
        }
        fillRefNames(rows);
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", rows);
    }

    /** F-10：货主级操作审计检索（开放 API 调用 + 建议覆盖 + 质检审批留痕） */
    public Map<String, Object> auditPage(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        List<Object> args = new ArrayList<>();
        List<String> conds = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                conds.add("1 = 0");
            } else {
                conds.add("owner_id IN (" + String.join(",", java.util.Collections.nCopies(allowed.size(), "?")) + ")");
                args.addAll(allowed);
            }
        } else if (body.get("ownerId") != null) {
            ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(body.get("ownerId"))));
            conds.add("owner_id = ?");
            args.add(Long.valueOf(String.valueOf(body.get("ownerId"))));
        }
        String where = conds.isEmpty() ? "1 = 1" : String.join(" AND ", conds);
        String unionSql = """
                SELECT id, source, operator, owner_id, detail, status_code, cost_ms, request_id, error_msg, create_time FROM (
                  SELECT id, 'OPEN_API_CALL' AS source, app_code AS operator, owner_id, api_path AS detail,
                         status_code, cost_ms, request_id, error_msg, create_time
                  FROM wms_api_call_log WHERE deleted = 0
                  UNION ALL
                  SELECT id, 'ADVICE_OVERRIDE' AS source, confirmed_by AS operator, owner_id, advice_no AS detail,
                         NULL AS status_code, NULL AS cost_ms, advice_no AS request_id, override_reason AS error_msg,
                         confirmed_at AS create_time
                  FROM wms_putaway_advice WHERE deleted = 0 AND status = 'OVERRIDDEN'
                  UNION ALL
                  SELECT id, 'QC_APPROVAL' AS source, handle_by AS operator, owner_id, hold_no AS detail,
                         NULL AS status_code, NULL AS cost_ms, hold_no AS request_id, reason AS error_msg,
                         handled_at AS create_time
                  FROM wms_qc_hold WHERE deleted = 0 AND handled_at IS NOT NULL
                ) a WHERE """ + " " + where;
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM (" + unionSql + ") t",
                Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                unionSql + " ORDER BY create_time DESC, id DESC LIMIT ?, ?", pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            r.put("id", String.valueOf(r.get("id")));
            r.put("ownerId", r.get("owner_id") == null ? "" : String.valueOf(r.get("owner_id")));
            r.put("apiPath", r.get("detail"));
        }
        fillRefNames(rows);
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", rows);
    }

    private BigDecimal inTransitQty(Object ownerParam) {
        try {
            List<Object> args = new ArrayList<>();
            String where = " WHERE deleted = 0 AND status IN ('IN_TRANSIT','TRANSIT') ";
            Set<Long> allowed = ownerScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) return BigDecimal.ZERO;
                where += " AND owner_id IN (" + String.join(",", java.util.Collections.nCopies(allowed.size(), "?")) + ") ";
                args.addAll(allowed);
            } else if (ownerParam != null) {
                ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(ownerParam)));
                where += " AND owner_id = ? ";
                args.add(Long.valueOf(String.valueOf(ownerParam)));
            }
            return nz(jdbcTemplate.queryForObject(
                    "SELECT SUM(qty) FROM wms_transfer_order " + where, BigDecimal.class, args.toArray()));
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private void appendOwnerCond(List<String> conds, List<Object> args, Object ownerParam) {
        // 显式指定货主必须先过权限门，禁止「静默收窄」掩盖越权请求
        if (ownerParam != null) {
            Long requested = Long.valueOf(String.valueOf(ownerParam));
            ownerScopeGuard.assertQueryAllowed(requested);
            conds.add("i.owner_id = ?");
            args.add(requested);
            return;
        }
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                conds.add("1 = 0");
            } else {
                conds.add("i.owner_id IN (" + String.join(",", java.util.Collections.nCopies(allowed.size(), "?")) + ")");
                args.addAll(allowed);
            }
        }
    }

    /** 把看板 / 库存 / 审计记录中的外键 ID 追加翻译为业务名称，保留原 ID 便于下钻与对账。 */
    private void fillRefNames(Collection<Map<String, Object>> rows) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        refNameResolver.fillOwners(rows, r -> asLong(r.get("ownerId")), (r, n) -> r.put("ownerName", n));
        refNameResolver.fillWarehouses(rows, r -> asLong(r.get("warehouseId")), (r, n) -> r.put("warehouseName", n));
        refNameResolver.fillLocations(rows, r -> asLong(r.get("locationId")), (r, n) -> r.put("locationCode", n));
        refNameResolver.fillSkus(rows, r -> asLong(r.get("skuId")), (r, n) -> r.put("skuName", n));
    }

    private static Long asLong(Object v) {
        if (v == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
