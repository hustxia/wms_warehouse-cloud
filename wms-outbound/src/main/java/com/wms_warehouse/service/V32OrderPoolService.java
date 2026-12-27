package com.wms_warehouse.service;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-05：出库单三池只读视图与人工优先级调整（不改既有波次合并条件与状态机）。
 */
@Service
public class V32OrderPoolService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> pools(Long warehouseId, String poolType) {
        List<Map<String, Object>> toAllocate = query(
                "SELECT * FROM wms_outbound_order WHERE deleted=0 AND status='CREATED' "
                        + "AND (? IS NULL OR warehouse_id=?) ORDER BY priority DESC, id ASC",
                warehouseId, warehouseId);
        List<Map<String, Object>> allocated = query(
                "SELECT * FROM wms_outbound_order WHERE deleted=0 AND status IN ('ALLOCATED','PICKING') "
                        + "AND (? IS NULL OR warehouse_id=?) ORDER BY priority DESC, id ASC",
                warehouseId, warehouseId);
        List<Map<String, Object>> shortage = query(
                "SELECT o.* FROM wms_outbound_order o WHERE o.deleted=0 AND o.status='CREATED' "
                        + "AND (? IS NULL OR o.warehouse_id=?) AND EXISTS ("
                        + "  SELECT 1 FROM wms_outbound_order_item i WHERE i.deleted=0 AND i.order_id=o.id "
                        + "  AND i.order_qty > i.allocated_qty AND NOT EXISTS ("
                        + "    SELECT 1 FROM wms_inventory.wms_inventory v WHERE v.deleted=0 AND v.sku_id=i.sku_id "
                        + "    AND v.qty_available >= (i.order_qty - i.allocated_qty))) "
                        + "ORDER BY o.priority DESC, o.id ASC",
                warehouseId, warehouseId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("toAllocate", pageOut(toAllocate));
        out.put("allocated", pageOut(allocated));
        out.put("shortage", pageOut(shortage));
        out.put("counts", Map.of("toAllocate", toAllocate.size(), "allocated", allocated.size(),
                "shortage", shortage.size()));
        if (poolType != null && !poolType.isBlank() && !out.containsKey(poolType)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "未知订单池：" + poolType);
        }
        return out;
    }

    public Map<String, Object> priority(Long orderId, Integer priority) {
        if (priority == null) throw new BusinessException(BizCode.FIELD_READONLY, "priority 不能为空");
        Long uid = UserContext.getUserId();
        int n = jdbcTemplate.update(
                "UPDATE wms_outbound_order SET priority=?, update_by=? WHERE id=? AND deleted=0",
                priority, uid, orderId);
        if (n != 1) throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderId);
        // 操作日志留痕（与 sys_oper_log 同库，不吞异常）
        String who = UserContext.getUsername() == null ? "system" : UserContext.getUsername();
        jdbcTemplate.update(
                "INSERT INTO sys_oper_log (title, oper_type, method, request_uri, request_method, oper_param, "
                        + "status, error_msg, oper_name, oper_ip, create_time) "
                        + "VALUES ('订单池优先级调整', 'ORDER_PRIORITY', 'V32OrderPoolService.priority', ?, 'POST', ?, 0, '', ?, '127.0.0.1', NOW())",
                "/wms_outbound_order/" + orderId + "/priority", "priority=" + priority, who);
        return Map.of("id", String.valueOf(orderId), "priority", priority);
    }

    private List<Map<String, Object>> query(String sql, Object... args) {
        return jdbcTemplate.queryForList(sql, args);
    }

    private static List<Map<String, Object>> pageOut(List<Map<String, Object>> rows) {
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
