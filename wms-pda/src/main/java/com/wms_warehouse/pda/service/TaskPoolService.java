package com.wms_warehouse.pda.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.pda.entity.WmsTaskPool;
import com.wms_warehouse.pda.mapper.WmsTaskPoolMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.1 F-04：任务池、指派与抢单。
 *
 * <p>抢单用条件 UPDATE 保证原子性；同步回写原任务表的 assignee_id / 状态（仅任务元数据，
 * 不触碰库存与单据业务字段）。
 */
@Service
public class TaskPoolService {

    @Autowired
    private WmsTaskPoolMapper poolMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> list(Integer pageNum, Integer pageSize, Long warehouseId,
                                    String taskType, String status, String assignee) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        LambdaQueryWrapper<WmsTaskPool> w = new LambdaQueryWrapper<WmsTaskPool>()
                .eq(warehouseId != null, WmsTaskPool::getWarehouseId, warehouseId)
                .eq(taskType != null && !taskType.isBlank(), WmsTaskPool::getTaskType, taskType)
                .eq(status != null && !status.isBlank(), WmsTaskPool::getStatus, status)
                .eq(assignee != null && !assignee.isBlank(), WmsTaskPool::getAssignee, assignee)
                .orderByDesc(WmsTaskPool::getPriority)
                .orderByAsc(WmsTaskPool::getId);
        IPage<WmsTaskPool> page = poolMapper.selectPage(new Page<>(pn, ps), w);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page.getRecords());
        out.put("total", page.getTotal());
        return out;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> sync() {
        int putaway = 0;
        List<Map<String, Object>> pws = jdbcTemplate.queryForList(
                "SELECT t.id, t.task_no, t.order_id, t.sku_id, t.to_location AS location_id, t.batch_no, t.task_qty, "
                        + "COALESCE(o.warehouse_id, 1001) AS warehouse_id "
                        + "FROM wms_putaway_task t LEFT JOIN wms_inbound_order o ON o.id = t.order_id "
                        + "WHERE t.deleted = 0 AND t.status IN ('PENDING','ASSIGNED')");
        for (Map<String, Object> r : pws) {
            putaway += insertIfAbsent("PUTAWAY", r);
        }
        int pick = 0;
        List<Map<String, Object>> pks = jdbcTemplate.queryForList(
                "SELECT t.id, t.task_no, t.order_id, t.sku_id, t.location_id, t.batch_no, t.task_qty, "
                        + "COALESCE(o.warehouse_id, 1001) AS warehouse_id "
                        + "FROM wms_pick_task t LEFT JOIN wms_outbound_order o ON o.id = t.order_id "
                        + "WHERE t.deleted = 0 AND t.status IN ('PENDING','ASSIGNED')");
        for (Map<String, Object> r : pks) {
            pick += insertIfAbsent("PICK", r);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("putaway", putaway);
        out.put("pick", pick);
        out.put("added", putaway + pick);
        return out;
    }

    private int insertIfAbsent(String type, Map<String, Object> r) {
        Long taskId = ((Number) r.get("id")).longValue();
        String poolNo = ("PUTAWAY".equals(type) ? "POOL-PW-" : "POOL-PK-") + taskId;
        return jdbcTemplate.update(
                "INSERT IGNORE INTO wms_task_pool (id, pool_no, task_type, task_id, task_no, order_id, "
                        + "warehouse_id, sku_id, location_id, batch_no, task_qty, status, priority) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'POOL', 0)",
                IdWorker.getId(), poolNo, type, taskId, r.get("task_no"), r.get("order_id"),
                r.get("warehouse_id"), r.get("sku_id"), r.get("location_id"), r.get("batch_no"), r.get("task_qty"));
    }

    public Map<String, Object> assign(Long poolId, String assignee) {
        return changeAssignee(poolId, assignee, false);
    }

    public Map<String, Object> claim(Long poolId, String assignee) {
        return changeAssignee(poolId, assignee, true);
    }

    private Map<String, Object> changeAssignee(Long poolId, String assignee, boolean claimOnly) {
        checkUser(assignee);
        WmsTaskPool pool = poolMapper.selectById(poolId);
        if (pool == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "池任务不存在：" + poolId);
        }
        if (claimOnly && !"POOL".equals(pool.getStatus())) {
            throw new BusinessException(BizCode.FIELD_READONLY, "任务已被抢走");
        }
        String fromStatus = claimOnly ? "POOL" : pool.getStatus();
        int updated = jdbcTemplate.update(
                "UPDATE wms_task_pool SET status='ASSIGNED', assignee=?, claimed_at=NOW() "
                        + "WHERE id=? AND deleted=0 AND status=?", assignee, poolId, fromStatus);
        if (updated != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "任务状态已变化，请刷新后重试");
        }
        syncOriginalTask(pool.getTaskType(), pool.getTaskId(), "ASSIGNED", assignee);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("poolId", String.valueOf(poolId));
        out.put("status", "ASSIGNED");
        out.put("assignee", assignee);
        return out;
    }

    public Map<String, Object> release(Long poolId, String operator) {
        WmsTaskPool pool = poolMapper.selectById(poolId);
        if (pool == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "池任务不存在：" + poolId);
        }
        int updated = jdbcTemplate.update(
                "UPDATE wms_task_pool SET status='POOL', assignee=NULL, claimed_at=NULL "
                        + "WHERE id=? AND deleted=0 AND status='ASSIGNED'", poolId);
        if (updated != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仅已指派任务可释放");
        }
        syncOriginalTask(pool.getTaskType(), pool.getTaskId(), "PENDING", null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("poolId", String.valueOf(poolId));
        out.put("status", "POOL");
        out.put("operator", operator);
        return out;
    }

    /** 作业成功后调用，把池任务置 DONE；未占用池的任务（poolId 为空）直接跳过。 */
    public String finish(Long poolId) {
        if (poolId == null) return "SKIPPED";
        int updated = jdbcTemplate.update(
                "UPDATE wms_task_pool SET status='DONE', finished_at=NOW() "
                        + "WHERE id=? AND deleted=0 AND status IN ('POOL','ASSIGNED','DOING')", poolId);
        if (updated != 1) {
            WmsTaskPool pool = poolMapper.selectById(poolId);
            if (pool != null && "DONE".equals(pool.getStatus())) {
                return "DONE";
            }
            throw new BusinessException(BizCode.FIELD_READONLY, "池任务状态不允许完成：" + poolId);
        }
        return "DONE";
    }

    public Map<String, Object> progress(Long warehouseId) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> byStatus = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT status, COUNT(*) AS cnt FROM wms_task_pool WHERE deleted=0 "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY status", warehouseId, warehouseId)) {
            byStatus.put(String.valueOf(r.get("status")), r.get("cnt"));
        }
        Map<String, Object> byType = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT task_type, COUNT(*) AS cnt FROM wms_task_pool WHERE deleted=0 "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY task_type", warehouseId, warehouseId)) {
            byType.put(String.valueOf(r.get("task_type")), r.get("cnt"));
        }
        Map<String, Object> byAssignee = new LinkedHashMap<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(
                "SELECT assignee, COUNT(*) AS cnt FROM wms_task_pool WHERE deleted=0 AND assignee IS NOT NULL "
                        + "AND (? IS NULL OR warehouse_id=?) GROUP BY assignee", warehouseId, warehouseId)) {
            byAssignee.put(String.valueOf(r.get("assignee")), r.get("cnt"));
        }
        out.put("total", jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_task_pool WHERE deleted=0 AND (? IS NULL OR warehouse_id=?)",
                Integer.class, warehouseId, warehouseId));
        out.put("byStatus", byStatus);
        out.put("byType", byType);
        out.put("byAssignee", byAssignee);
        return out;
    }

    public void checkUser(String username) {
        if (username == null || username.isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "作业员不能为空");
        }
        // sys_user 无 status 列，按 lock_until 判断是否被锁定（与 wms-system 登录口径一致）
        Integer ok = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user WHERE username=? AND deleted=0 "
                        + "AND (lock_until IS NULL OR lock_until < NOW())", Integer.class, username);
        if (ok == null || ok == 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "作业员不可用：" + username);
        }
    }

    public void syncOriginalTask(String type, Long taskId, String status, String assignee) {
        String table = "PICK".equals(type) ? "wms_pick_task" : "wms_putaway_task";
        Long userId = assignee == null ? null : jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username=? AND deleted=0", Long.class, assignee);
        jdbcTemplate.update("UPDATE " + table + " SET status=?, assignee_id=? WHERE id=? AND deleted=0",
                status, userId, taskId);
    }
}
