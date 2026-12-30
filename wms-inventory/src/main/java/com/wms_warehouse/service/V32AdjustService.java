package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.client.FlowClient;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-08 下半：独立库存调整单，审批通过后才允许执行。
 *
 * <p>执行顺序（防半提交）：先经 InventoryCoreService 改库存并写流水（@DS("inv") 独立事务），
 * 成功后回主库条件 UPDATE status='EXECUTED' WHERE status='APPROVED'；
 * 禁止跨库 @Transactional，也禁止先改单据状态后改库存。
 */
@Service
public class V32AdjustService {

    private static final String FLOW_CODE = "wms_inv_adjust";

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private FlowClient flowClient;

    @Autowired
    private InventoryCoreService inventoryCoreService;

    @Autowired
    private V32InvQuery invQuery;

    public Map<String, Object> page(Integer pageNum, Integer pageSize, String status, String adjustType) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND status = ? "); args.add(status.trim()); }
        if (adjustType != null && !adjustType.isBlank()) { where.append(" AND adjust_type = ? "); args.add(adjustType.trim()); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_inventory_adjust" + where, Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_inventory_adjust" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) records.add(stringifyIds(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? 0 : total);
        return out;
    }

    public Map<String, Object> create(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        List<Map<String, Object>> exists = jdbcTemplate.queryForList(
                "SELECT * FROM wms_inventory_adjust WHERE request_id = ? AND deleted = 0 LIMIT 1", requestId);
        if (!exists.isEmpty()) {
            Map<String, Object> out = stringifyIds(exists.get(0));
            out.put("replayed", true);
            return out;
        }
        String type = requireStr(body, "adjustType");
        if (!"INCREASE".equals(type) && !"DECREASE".equals(type)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调整类型只能 INCREASE / DECREASE");
        }
        BigDecimal qty = new BigDecimal(String.valueOf(body.get("qty")));
        if (qty.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调整数量必须大于 0");
        }
        Long id = IdWorker.getId();
        String no = "ADJ-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%06d", Math.abs(id % 1000000));
        // V4.1 F-06：调整单货主取自目标库存行（跨库只读同一实例）；历史无对应库存时为 NULL，仅超管可见
        String adjustBatch = str(body.get("batchNo")) == null ? "" : str(body.get("batchNo"));
        List<Long> adjustOwners = jdbcTemplate.queryForList(
                "SELECT owner_id FROM wms_inventory.wms_inventory WHERE warehouse_id=? AND sku_id=? "
                        + "AND location_id=? AND batch_no=? AND deleted=0 AND owner_id IS NOT NULL LIMIT 1",
                Long.class, num(body.get("warehouseId")), num(body.get("skuId")), num(body.get("locationId")), adjustBatch);
        Long adjustOwnerId = adjustOwners.isEmpty() ? null : adjustOwners.get(0);
        int n = jdbcTemplate.update(
                "INSERT INTO wms_inventory_adjust (id, adjust_no, warehouse_id, sku_id, location_id, batch_no, "
                        + "adjust_type, qty, reason_code, reason, status, approval_status, request_id, owner_id, create_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', '0', ?, ?, ?)",
                id, no, num(body.get("warehouseId")), num(body.get("skuId")), num(body.get("locationId")),
                adjustBatch, type, qty, requireStr(body, "reasonCode"), str(body.get("reason")),
                requestId, adjustOwnerId, operator());
        if (n != 1) throw new BusinessException(BizCode.BIZ_FAIL, "调整单创建失败");
        return Map.of("id", String.valueOf(id), "adjustNo", no, "status", "DRAFT", "approvalStatus", "0");
    }

    public Map<String, Object> submit(Long id, Map<String, Object> body) {
        requireRow(id);
        flowClient.call("SUBMIT", FLOW_CODE, id, str(body.get("comment")), operator());
        int n = jdbcTemplate.update(
                "UPDATE wms_inventory_adjust SET status='IN_APPROVAL', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='DRAFT' AND approval_status='1'", operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "调整单状态已变化，请刷新后重试");
        return Map.of("id", String.valueOf(id), "status", "IN_APPROVAL", "approvalStatus", "1");
    }

    public Map<String, Object> approve(Long id, Map<String, Object> body) {
        requireRow(id);
        flowClient.call("APPROVE", FLOW_CODE, id, str(body.get("comment")), operator());
        int n = jdbcTemplate.update(
                "UPDATE wms_inventory_adjust SET status='APPROVED', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='IN_APPROVAL' AND approval_status='2'", operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "调整单状态已变化，请刷新后重试");
        return Map.of("id", String.valueOf(id), "status", "APPROVED", "approvalStatus", "2");
    }

    public Map<String, Object> reject(Long id, Map<String, Object> body) {
        requireRow(id);
        flowClient.call("REJECT", FLOW_CODE, id, str(body.get("comment")), operator());
        int n = jdbcTemplate.update(
                "UPDATE wms_inventory_adjust SET status='REJECTED', update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='IN_APPROVAL' AND approval_status='3'", operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "调整单状态已变化，请刷新后重试");
        return Map.of("id", String.valueOf(id), "status", "REJECTED", "approvalStatus", "3");
    }

    public Map<String, Object> execute(Long id, Map<String, Object> body) {
        Map<String, Object> row = requireRow(id);
        String executeRequestId = requireStr(body, "requestId");
        // 幂等重放要先于状态校验：首次执行成功后状态已变 EXECUTED，重放需回放原结果而不是报未审批
        if (executeRequestId.equals(str(row.get("execute_request_id"))) && "EXECUTED".equals(str(row.get("status")))) {
            Map<String, Object> replay = stringifyIds(row);
            replay.put("replayed", true);
            return replay;
        }
        if (!"APPROVED".equals(str(row.get("status"))) || !"2".equals(str(row.get("approval_status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "调整单未审批通过");
        }
        Long warehouseId = num(row.get("warehouse_id"));
        Long skuId = num(row.get("sku_id"));
        Long locationId = num(row.get("location_id"));
        String batchNo = str(row.get("batch_no"));
        BigDecimal qty = new BigDecimal(String.valueOf(row.get("qty")));
        String adjustNo = str(row.get("adjust_no"));
        String remark = "V3.2 调整单 " + adjustNo + "：" + str(row.get("reason_code"));
        if ("INCREASE".equals(str(row.get("adjust_type")))) {
            InventoryKey key = new InventoryKey(warehouseId, 1001L, skuId, locationId,
                    batchNo == null ? "" : batchNo, null, null);
            inventoryCoreService.increaseOnHand(key, qty, "ADJUST", adjustNo, remark);
        } else {
            Long inventoryId = invQuery.findInventoryId(warehouseId, skuId, locationId, batchNo);
            if (inventoryId == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "待调整库存不存在：" + adjustNo);
            }
            inventoryCoreService.decreaseOnHand(inventoryId, qty, "ADJUST", adjustNo, remark);
        }
        // 先库存后状态：条件 UPDATE 保证并发执行仅一次落状态
        int n = jdbcTemplate.update(
                "UPDATE wms_inventory_adjust SET status='EXECUTED', execute_request_id=?, executed_at=NOW(), "
                        + "execute_msg=?, update_by=? WHERE id=? AND deleted=0 AND status='APPROVED' AND approval_status='2'",
                executeRequestId, "库存已调整", operator(), id);
        if (n != 1) {
            Map<String, Object> latest = requireRow(id);
            if ("EXECUTED".equals(str(latest.get("status")))) {
                Map<String, Object> replay = stringifyIds(latest);
                replay.put("replayed", true);
                return replay;
            }
            throw new BusinessException(BizCode.FIELD_READONLY, "调整单并发状态已变化");
        }
        return Map.of("id", String.valueOf(id), "status", "EXECUTED", "adjustQty", qty.stripTrailingZeros().toPlainString());
    }

    public Map<String, Object> flow(Long id) {
        requireRow(id);
        String user = operator();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("state", flowClient.stateOf(FLOW_CODE, id, user));
        out.put("records", flowClient.recordsOf(FLOW_CODE, id, user));
        return out;
    }

    private Map<String, Object> requireRow(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_inventory_adjust WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "调整单不存在：" + id);
        return rows.get(0);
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

    private static Map<String, Object> stringifyIds(Map<String, Object> src) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : src.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            out.put(k, v != null && ("id".equals(k) || k.endsWith("_id")) ? String.valueOf(v) : v);
        }
        return out;
    }
}
