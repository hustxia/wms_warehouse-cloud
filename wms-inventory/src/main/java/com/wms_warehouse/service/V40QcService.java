package com.wms_warehouse.service;

import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V4.0 F-09：质检不合格隔离、批次冻结/解冻审批、效期临期自动锁定。
 *
 * <p>冻结/解冻一律经 {@link InventoryCoreService#lock} / {@link InventoryCoreService#unlock}
 * 走库存唯一写入口与 LOCK/UNLOCK 流水，绝不直接改 qty_locked。
 *
 * <p>跨库事务禁令：本服务 JdbcTemplate 走默认主库（wms_warehouse），
 * 库存写入经 InventoryCoreService 的 @DS("inv") 独立事务，绝不在外层加 @Transactional/@DS("master")，
 * 否则动态数据源会沿用外层主库连接导致库存表落到主库。
 */
@Service
public class V40QcService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    public Map<String, Object> hold(Map<String, Object> body) {
        Long ownerId = body.get("ownerId") == null ? null : Long.valueOf(String.valueOf(body.get("ownerId")));
        Long warehouseId = body.get("warehouseId") == null ? null : Long.valueOf(String.valueOf(body.get("warehouseId")));
        Long skuId = body.get("skuId") == null ? null : Long.valueOf(String.valueOf(body.get("skuId")));
        String batchNo = body.get("batchNo") == null ? "" : String.valueOf(body.get("batchNo"));
        String holdType = body.get("holdType") == null ? "QC_FAIL" : String.valueOf(body.get("holdType"));
        if (ownerId == null || warehouseId == null || skuId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId/warehouseId/skuId 必填");
        }
        if (!List.of("QC_FAIL", "EXPIRY", "BATCH_FREEZE").contains(holdType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "holdType 仅支持 QC_FAIL/EXPIRY/BATCH_FREEZE");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String holdNo = "QC-" + holdType + "-" + System.nanoTime();
        String by = UserContext.getUsername() == null ? "system" : UserContext.getUsername();
        // 先经库存唯一入口锁定（@DS("inv") 独立事务），成功后再落主库管控单，避免孤儿单据
        List<Map<String, Object>> invs = jdbcTemplate.queryForList("""
                SELECT id, qty_available FROM wms_inventory.wms_inventory
                WHERE deleted=0 AND owner_id=? AND warehouse_id=? AND sku_id=? AND batch_no=?
                  AND qty_available > 0
                ORDER BY qty_available DESC LIMIT 1
                """, ownerId, warehouseId, skuId, batchNo);
        BigDecimal locked = BigDecimal.ZERO;
        Long inventoryId = null;
        if (!invs.isEmpty()) {
            inventoryId = Long.valueOf(String.valueOf(invs.get(0).get("id")));
            locked = (BigDecimal) invs.get(0).get("qty_available");
            inventoryCoreService.lock(inventoryId, locked, holdType, holdNo);
        }
        try {
            jdbcTemplate.update("""
                    INSERT INTO wms_qc_hold
                        (hold_no, owner_id, warehouse_id, sku_id, batch_no, hold_type, status,
                         approve_status, reason, inventory_id, locked_qty, location_id, create_by)
                    VALUES (?, ?, ?, ?, ?, ?, 'ACTIVE', 'PENDING', ?, ?, ?, ?, ?)
                    """, holdNo, ownerId, warehouseId, skuId, batchNo, holdType,
                    body.get("reason"), inventoryId, locked, body.get("locationId") == null ? null
                            : Long.valueOf(String.valueOf(body.get("locationId"))), by);
        } catch (DuplicateKeyException e) {
            if (inventoryId != null) {
                inventoryCoreService.unlock(inventoryId, locked, holdType, holdNo);
            }
            throw new BusinessException(BizCode.BIZ_FAIL, "该批次已存在同类型质检/冻结管控");
        }
        Long id = jdbcTemplate.queryForObject("SELECT id FROM wms_qc_hold WHERE hold_no=?", Long.class, holdNo);
        return Map.of("id", String.valueOf(id), "holdNo", holdNo, "holdType", holdType,
                "status", "ACTIVE", "approveStatus", "PENDING",
                "inventoryId", inventoryId == null ? "" : String.valueOf(inventoryId),
                "lockedQty", locked);
    }

    /** 审批：approved=true 批准解冻并精确释放锁定量；approved=false 维持冻结 */
    public Map<String, Object> approve(Long id, Map<String, Object> body) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_qc_hold WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "质检管控单不存在：" + id);
        }
        Map<String, Object> h = rows.get(0);
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(h.get("owner_id"))));
        if (!"PENDING".equals(String.valueOf(h.get("approve_status")))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "管控单已审批，不可重复处理");
        }
        boolean approved = Boolean.parseBoolean(String.valueOf(body.getOrDefault("approved", "true")));
        String approveStatus = approved ? "APPROVED" : "REJECTED";
        String status = approved ? "RELEASED" : "ACTIVE";
        String by = UserContext.getUsername() == null ? "system" : UserContext.getUsername();
        if (approved && h.get("inventory_id") != null && nz((BigDecimal) h.get("locked_qty")).signum() > 0) {
            inventoryCoreService.unlock(Long.valueOf(String.valueOf(h.get("inventory_id"))),
                    (BigDecimal) h.get("locked_qty"), String.valueOf(h.get("hold_type")),
                    String.valueOf(h.get("hold_no")));
        }
        jdbcTemplate.update("""
                UPDATE wms_qc_hold SET approve_status=?, status=?, handle_by=?, handled_at=NOW(), update_time=NOW()
                WHERE id=? AND approve_status='PENDING'
                """, approveStatus, status, by, id);
        return Map.of("id", String.valueOf(id), "holdNo", h.get("hold_no"),
                "approveStatus", approveStatus, "status", status, "handledBy", by);
    }

    /** 临期自动锁定：扫描 30 天内到期批次并生成 EXPIRY 管控（不重复） */
    public Map<String, Object> lockExpiring(Map<String, Object> body) {
        int days = body.get("days") == null ? 30 : Integer.parseInt(String.valueOf(body.get("days")));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT DISTINCT owner_id, warehouse_id, sku_id, batch_no
                FROM wms_inventory.wms_inventory
                WHERE deleted=0 AND qty_on_hand>0 AND expiry_date IS NOT NULL
                  AND DATEDIFF(expiry_date, CURDATE()) BETWEEN 0 AND ?
                LIMIT 50
                """, days);
        int created = 0;
        for (Map<String, Object> r : rows) {
            Long ownerId = Long.valueOf(String.valueOf(r.get("owner_id")));
            Set<Long> allowed = ownerScopeGuard.allowedOrNull();
            if (allowed != null && !allowed.contains(ownerId)) continue;
            try {
                hold(Map.of("ownerId", ownerId, "warehouseId", r.get("warehouse_id"),
                        "skuId", r.get("sku_id"), "batchNo", r.get("batch_no"),
                        "holdType", "EXPIRY", "reason", "临期" + days + "天自动锁定"));
                created++;
            } catch (BusinessException ignored) {
                // 已存在同类型管控，跳过
            }
        }
        return Map.of("scanned", rows.size(), "created", created, "days", days);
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
        if (body.get("status") != null) {
            where.append(" AND status = ? ");
            args.add(String.valueOf(body.get("status")));
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_qc_hold " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, hold_no, owner_id, warehouse_id, sku_id, batch_no, hold_type, status,
                       approve_status, reason, locked_qty, handle_by, handled_at, create_time
                FROM wms_qc_hold """ + where + " ORDER BY id DESC LIMIT ?, ?", pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            for (String k : List.of("id", "owner_id", "warehouse_id", "sku_id")) {
                if (r.get(k) != null) r.put(k, String.valueOf(r.get(k)));
            }
        }
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", rows);
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }
}
