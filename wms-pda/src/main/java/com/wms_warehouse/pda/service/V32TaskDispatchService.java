package com.wms_warehouse.pda.service;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.pda.client.StocktakeClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-06/F-10：任务看板调度（重分配、超时回收、绩效只读）与 PDA 盲盘录实盘。
 */
@Service
public class V32TaskDispatchService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TaskPoolService taskPoolService;

    @Autowired
    private PdaScanService scanService;

    @Autowired
    private StocktakeClient stocktakeClient;

    public Map<String, Object> board(Long warehouseId, String taskType, String status, String assignee) {
        StringBuilder where = new StringBuilder(" WHERE deleted=0 ");
        List<Object> args = new ArrayList<>();
        if (warehouseId != null) { where.append(" AND warehouse_id=? "); args.add(warehouseId); }
        if (taskType != null && !taskType.isBlank()) { where.append(" AND task_type=? "); args.add(taskType.trim()); }
        if (status != null && !status.isBlank()) { where.append(" AND status=? "); args.add(status.trim()); }
        if (assignee != null && !assignee.isBlank()) { where.append(" AND assignee=? "); args.add(assignee.trim()); }
        Map<String, Object> byStatus = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM wms_task_pool" + where + " GROUP BY status", args.toArray())) {
            byStatus.put(String.valueOf(r.get("status")), r.get("cnt"));
        }
        Map<String, Object> byAssignee = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT assignee, COUNT(*) AS cnt FROM wms_task_pool" + where
                        + " AND assignee IS NOT NULL GROUP BY assignee", args.toArray())) {
            byAssignee.put(String.valueOf(r.get("assignee")), r.get("cnt"));
        }
        List<Map<String, Object>> records = jdbcTemplate.queryForList(
                "SELECT * FROM wms_task_pool" + where + " ORDER BY priority DESC, id ASC LIMIT 200", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("byStatus", byStatus);
        out.put("byAssignee", byAssignee);
        out.put("total", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_task_pool" + where, Integer.class, args.toArray()));
        out.put("records", stringifyIds(records));
        return out;
    }

    /** 重分配：仅允许 POOL / ASSIGNED 状态（DONE 不可抢回），条件 UPDATE 防并发。 */
    public Map<String, Object> reassign(Long poolId, String assignee) {
        taskPoolService.checkUser(assignee);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_task_pool WHERE id=? AND deleted=0", poolId);
        if (rows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "池任务不存在：" + poolId);
        Map<String, Object> row = rows.get(0);
        String status = String.valueOf(row.get("status"));
        if (!"POOL".equals(status) && !"ASSIGNED".equals(status)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仅待抢/已指派任务可重分配");
        }
        int n = jdbcTemplate.update(
                "UPDATE wms_task_pool SET status='ASSIGNED', assignee=?, claimed_at=NOW(), update_by=? "
                        + "WHERE id=? AND deleted=0 AND status=?", assignee, operator(), poolId, status);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "任务状态已变化，请刷新后重试");
        taskPoolService.syncOriginalTask(String.valueOf(row.get("task_type")),
                ((Number) row.get("task_id")).longValue(), "ASSIGNED", assignee);
        return Map.of("poolId", String.valueOf(poolId), "status", "ASSIGNED", "assignee", assignee);
    }

    /** 超时回收：查回池任务并同步原任务状态为 PENDING，避免直接一条 UPDATE 漏同步。 */
    public Map<String, Object> reclaim(Integer timeoutMinutes, Long warehouseId) {
        int minutes = timeoutMinutes == null || timeoutMinutes < 1 ? 60 : timeoutMinutes;
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_task_pool WHERE deleted=0 AND status IN ('ASSIGNED','DOING') "
                        + "AND claimed_at < DATE_SUB(NOW(), INTERVAL ? MINUTE) AND (? IS NULL OR warehouse_id=?)",
                minutes, warehouseId, warehouseId);
        int reclaimed = 0;
        for (Map<String, Object> row : rows) {
            Long poolId = ((Number) row.get("id")).longValue();
            int n = jdbcTemplate.update(
                    "UPDATE wms_task_pool SET status='POOL', assignee=NULL, claimed_at=NULL, update_by=? "
                            + "WHERE id=? AND deleted=0 AND status IN ('ASSIGNED','DOING')", operator(), poolId);
            if (n == 1) {
                taskPoolService.syncOriginalTask(String.valueOf(row.get("task_type")),
                        ((Number) row.get("task_id")).longValue(), "PENDING", null);
                reclaimed++;
            }
        }
        return Map.of("reclaimed", reclaimed, "timeoutMinutes", minutes);
    }

    /** 人员绩效只读统计（任务数/完成数/差错数，差错来自异常单责任人）。 */
    public Map<String, Object> performance(Long warehouseId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT assignee AS username, COUNT(*) AS task_count, "
                        + "SUM(CASE WHEN status='DONE' THEN 1 ELSE 0 END) AS done_count, "
                        + "COALESCE(SUM(task_qty),0) AS total_qty "
                        + "FROM wms_task_pool WHERE deleted=0 AND assignee IS NOT NULL "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY assignee ORDER BY done_count DESC",
                warehouseId, warehouseId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>(r);
            String username = String.valueOf(r.get("username"));
            Integer errors = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_exception_order WHERE deleted=0 AND responsible=? "
                            + "AND status NOT IN ('CLOSED')", Integer.class, username);
            m.put("errorCount", errors == null ? 0 : errors);
            out.add(m);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("records", out);
        result.put("total", out.size());
        return result;
    }

    /** PDA 盲盘/动态盘点：先解析 SKU 与库位，再经签名调库存域录实盘，响应不含账面数量。 */
    public Map<String, Object> stocktakeScan(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Map<String, Object> sku = scanService.lookupSku(str(body.get("skuBarcode")));
        Long locationId = body.get("locationCode") == null || str(body.get("locationCode")).isBlank()
                ? null : scanService.lookupLocation(str(body.get("locationCode")));
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", requestId);
        req.put("stocktakeId", num(body.get("stocktakeId")));
        req.put("skuId", sku.get("id"));
        req.put("locationId", locationId);
        req.put("batchNo", str(body.get("batchNo")));
        req.put("qty", new java.math.BigDecimal(String.valueOf(body.get("qty"))));
        Map<String, Object> counted = stocktakeClient.countItem(req);
        Map<String, Object> out = new LinkedHashMap<>(counted);
        out.put("passed", true);
        out.put("skuCode", sku.get("sku_code"));
        return out;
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

    private static List<Map<String, Object>> stringifyIds(List<Map<String, Object>> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String k = e.getKey();
                Object v = e.getValue();
                m.put(k, v != null && ("id".equals(k) || k.endsWith("_id")) ? String.valueOf(v) : v);
            }
            out.add(m);
        }
        return out;
    }
}
