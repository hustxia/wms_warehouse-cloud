package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V7.1 F-03/F-04：短拣确认 → 补拣任务派工 → 完成/取消闭环，以及「放弃补拣 = 缺货关闭订单行」。
 *
 * <p>状态机（非法跃迁一律 40000 拒绝）：{@code CREATED → ASSIGNED → DONE}，
 * {@code CREATED/ASSIGNED → CANCELLED}；{@code DONE} 与 {@code CANCELLED} 为终态。
 * <p><b>库存边界</b>：本服务**不写任何库存数量**，也不碰 {@code wms_inventory}。
 * 短拣确认只是把「账面已分配但实物不足」的差额登记为待补拣；补拣过账需要库存中心提供
 * 「按行补拣过账 / 释放占用」的内部端点（现有 InventoryClient 只有整单粒度），列为跨域待办。
 * <p><b>F-04</b>：放弃补拣走 {@code stockoutClose}，只把订单行置为 PARTIAL 并留缺货原因，
 * **绝不把出库单置为已发运**（出库单状态一行都不动）。
 */
@Service
public class V71RepickService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final List<String> STATUSES = List.of("CREATED", "ASSIGNED", "DONE", "CANCELLED");
    private static final Map<String, String> STATUS_LABELS = Map.of(
            "CREATED", "待派工", "ASSIGNED", "补拣中", "DONE", "补拣完成", "CANCELLED", "已取消");
    private static final List<String> REASON_CODES = List.of(
            "OUT_OF_STOCK", "SKU_DISABLED", "OWNER_CANCEL", "QUALITY_HOLD", "OTHER");
    private static final Map<String, String> REASON_LABELS = Map.of(
            "OUT_OF_STOCK", "库位无实物", "SKU_DISABLED", "SKU已停用",
            "OWNER_CANCEL", "货主取消", "QUALITY_HOLD", "质量暂扣", "OTHER", "其他");
    private static final List<String> READONLY_FIELDS = List.of(
            "status", "repickNo", "shortQty", "assigneeId", "assigneeName", "finishedAt", "cancelledAt");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== 元数据 ====================

    public Map<String, Object> meta() {
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("repickStatuses", STATUS_LABELS);
        enums.put("stockoutReasonCodes", REASON_LABELS);
        enums.put("readonlyFields", READONLY_FIELDS);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", "V7.1");
        out.put("enums", enums);
        out.put("stateMachine", "CREATED → ASSIGNED → DONE；CREATED/ASSIGNED → CANCELLED；DONE/CANCELLED 为终态");
        out.put("noInventoryWrite", true);
        out.put("currentUser", operator());
        return out;
    }

    // ==================== F-03 短拣确认 → 补拣任务 ====================

    /** 确认短拣：按拣货任务登记短拣量并生成补拣任务（CREATED）。 */
    public Map<String, Object> confirmShort(Map<String, Object> body) {
        rejectReadOnlyFields(body, "shortQty");
        return write(str(body, "requestId"), "V71_REPICK_CONFIRM", () -> {
            Map<String, Object> task = requirePickTask(body);
            Map<String, Object> order = requireOrder(toLong(task.get("orderId")));
            Long wh = toLong(order.get("warehouseId"));
            Long ow = toLong(order.get("ownerId"));
            warehouseScopeGuard.assertWriteWarehouse(wh);
            ownerScopeGuard.assertOwnerAllowed(ow);

            String taskStatus = String.valueOf(task.get("status"));
            if ("DONE".equals(taskStatus) || "CANCELLED".equals(taskStatus)) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "拣货任务已终态，不可登记短拣，当前状态：" + taskStatus);
            }
            BigDecimal taskQty = dec(task.get("taskQty"));
            if (taskQty == null || taskQty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "拣货任务数量异常，无法登记短拣：" + task.get("taskNo"));
            }
            BigDecimal shortQty = dec(body.get("shortQty"));
            if (shortQty == null || shortQty.compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "shortQty 必填且大于 0");
            }
            if (shortQty.compareTo(taskQty) >= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "短拣量必须小于拣货任务数量（整单未拣请走异常/取消流程）");
            }
            BigDecimal repickQty = dec(body.get("repickQty"));
            if (repickQty == null) {
                repickQty = shortQty;
            }
            if (repickQty.compareTo(BigDecimal.ZERO) <= 0 || repickQty.compareTo(shortQty) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "repickQty 必须大于 0 且不超过短拣量");
            }
            long pickTaskId = toLong(task.get("id"));
            Map<String, Object> active = one("SELECT id, repick_no FROM wms_repick_task "
                    + "WHERE pick_task_id = ? AND status IN ('CREATED', 'ASSIGNED') AND deleted = 0", pickTaskId);
            if (active != null) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "该拣货任务已有未闭环补拣任务：" + active.get("repickNo"));
            }
            BigDecimal registered = dec(scalar("SELECT COALESCE(SUM(short_qty), 0) FROM wms_repick_task "
                    + "WHERE pick_task_id = ? AND status <> 'CANCELLED' AND deleted = 0", pickTaskId));
            if (registered != null && registered.add(shortQty).compareTo(taskQty) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "累计短拣量超过拣货任务数量：" + registered + " + " + shortQty + " > " + taskQty);
            }
            long orderId = toLong(task.get("orderId"));
            long id = IdWorker.getId();
            String repickNo = nextNo("V71-RP");
            update("""
                    INSERT INTO wms_repick_task
                      (id, repick_no, pick_task_id, pick_task_no, order_id, order_no, item_id, sku_id, location_id,
                       batch_no, wave_no, warehouse_id, owner_id, short_qty, repick_qty, status,
                       confirmed_by, confirmed_at, short_reason, request_id, remark, create_by, update_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, NOW(), ?, ?, ?, ?, ?)
                    """, id, repickNo, pickTaskId, task.get("taskNo"), orderId, order.get("orderNo"),
                    toLong(task.get("itemId")), toLong(task.get("skuId")), toLong(task.get("locationId")),
                    task.get("batchNo"), task.get("waveNo"), wh, ow, shortQty, repickQty,
                    operator(), str(body, "shortReason"), str(body, "requestId"), str(body, "remark"),
                    operator(), operator());
            Map<String, Object> out = detailOf(id);
            out.put("created", true);
            out.put("noInventoryWrite", true);
            out.put("crossDomainTodo", "补拣过账需库存中心按行内部端点（现有 InventoryClient 仅整单粒度），本端点不改库存");
            return out;
        });
    }

    /** 派工：CREATED → ASSIGNED。 */
    public Map<String, Object> assign(Map<String, Object> body) {
        return transition(body, "V71_REPICK_ASSIGN", "ASSIGNED", (row, reqId) -> {
            String assigneeName = str(body, "assigneeName");
            if (!StringUtils.hasText(assigneeName)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "assigneeName 必填（处理人）");
            }
            return update("UPDATE wms_repick_task SET status = 'ASSIGNED', assignee_id = ?, assignee_name = ?, "
                            + "assigned_at = NOW(), update_by = ? WHERE id = ? AND deleted = 0 AND status = 'CREATED'",
                    lng(body, "assigneeId"), assigneeName, operator(), toLong(row.get("id")));
        });
    }

    /** 完成：ASSIGNED → DONE（未派工不能直接完成）。 */
    public Map<String, Object> done(Map<String, Object> body) {
        return transition(body, "V71_REPICK_DONE", "DONE", (row, reqId) -> update(
                "UPDATE wms_repick_task SET status = 'DONE', finished_at = NOW(), update_by = ? "
                        + "WHERE id = ? AND deleted = 0 AND status = 'ASSIGNED'",
                operator(), toLong(row.get("id"))));
    }

    /** 取消：CREATED/ASSIGNED → CANCELLED（终态后不可再取消）。 */
    public Map<String, Object> cancel(Map<String, Object> body) {
        return transition(body, "V71_REPICK_CANCEL", "CANCELLED", (row, reqId) -> {
            String reason = str(body, "reason");
            if (!StringUtils.hasText(reason)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reason 必填（取消原因）");
            }
            return update("UPDATE wms_repick_task SET status = 'CANCELLED', cancelled_at = NOW(), "
                            + "cancel_reason = ?, update_by = ? WHERE id = ? AND deleted = 0 "
                            + "AND status IN ('CREATED', 'ASSIGNED')",
                    reason, operator(), toLong(row.get("id")));
        });
    }

    // ==================== F-04 缺货关闭（放弃补拣） ====================

    /**
     * 缺货关闭：放弃补拣 → 补拣任务置 CANCELLED + 追加缺货关闭记录 + 订单行置 PARTIAL（部分满足）。
     * **出库单状态一行都不改**，尤其不会变成 SHIPPED（F-04 硬要求）。
     */
    public Map<String, Object> stockoutClose(Map<String, Object> body) {
        rejectReadOnlyFields(body, "shortQty", "repickNo");
        return write(str(body, "requestId"), "V71_STOCKOUT_CLOSE", () -> {
            Map<String, Object> row = requireRepick(str(body, "repickNo"));
            Map<String, Object> order = requireOrder(toLong(row.get("orderId")));
            Long wh = toLong(order.get("warehouseId"));
            Long ow = toLong(order.get("ownerId"));
            warehouseScopeGuard.assertWriteWarehouse(wh);
            ownerScopeGuard.assertOwnerAllowed(ow);
            String status = String.valueOf(row.get("status"));
            if ("DONE".equals(status) || "CANCELLED".equals(status)) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "非法状态跃迁：" + status + " → 缺货关闭（仅 CREATED/ASSIGNED 可关闭），补拣任务：" + row.get("repickNo"));
            }
            String orderStatus = String.valueOf(order.get("status"));
            if ("SHIPPED".equals(orderStatus)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "出库单已发运，不可缺货关闭订单行");
            }
            String reasonCode = str(body, "reasonCode");
            if (!StringUtils.hasText(reasonCode)) {
                reasonCode = "OUT_OF_STOCK";
            }
            if (!REASON_CODES.contains(reasonCode)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reasonCode 必须为 " + String.join("/", REASON_CODES));
            }
            String reason = str(body, "reason");
            if (!StringUtils.hasText(reason)) {
                reason = REASON_LABELS.get(reasonCode);
            }
            long repickId = toLong(row.get("id"));
            int n = update("UPDATE wms_repick_task SET status = 'CANCELLED', cancelled_at = NOW(), "
                            + "cancel_reason = ?, update_by = ? WHERE id = ? AND deleted = 0 "
                            + "AND status IN ('CREATED', 'ASSIGNED')",
                    "缺货关闭：" + reason, operator(), repickId);
            if (n != 1) {
                throw new BusinessException(BizCode.BIZ_FAIL, "非法状态跃迁：补拣任务状态已变化，请刷新后重试");
            }
            long itemId = toLong(row.get("itemId"));
            Map<String, Object> item = one("SELECT id, order_id, line_no, sku_id, order_qty, picked_qty, status "
                    + "FROM wms_outbound_order_item WHERE id = ? AND deleted = 0", itemId);
            if (item == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "出库单明细不存在：" + itemId);
            }
            BigDecimal orderQty = dec(item.get("orderQty"));
            BigDecimal pickedQty = dec(item.get("pickedQty"));
            boolean full = orderQty != null && pickedQty != null && pickedQty.compareTo(orderQty) >= 0;
            String itemStatusAfter = full ? "DONE" : "PARTIAL";
            // wms_outbound_order_item.update_by 为 bigint，不能用用户名字符串写入
            update("UPDATE wms_outbound_order_item SET status = ?, update_by = ? WHERE id = ? AND deleted = 0",
                    itemStatusAfter, UserContext.getUserId(), itemId);

            long id = IdWorker.getId();
            String closeNo = nextNo("V71-SO");
            update("""
                    INSERT INTO wms_stockout_close
                      (id, close_no, repick_id, repick_no, order_id, order_no, item_id, line_no, sku_id,
                       warehouse_id, owner_id, short_qty, closed_qty, reason_code, reason,
                       order_status_before, item_status_after, operator, request_id, create_by, update_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, id, closeNo, repickId, row.get("repickNo"), toLong(row.get("orderId")), row.get("orderNo"),
                    itemId, item.get("lineNo"), toLong(item.get("skuId")), wh, ow,
                    dec(row.get("shortQty")), dec(row.get("repickQty")), reasonCode, reason,
                    orderStatus, itemStatusAfter, operator(), str(body, "requestId"), operator(), operator());

            Map<String, Object> out = one("SELECT * FROM wms_stockout_close WHERE id = ?", id);
            out.put("reasonCodeLabel", REASON_LABELS.getOrDefault(reasonCode, reasonCode));
            out.put("itemStatusAfter", itemStatusAfter);
            out.put("orderStatus", orderStatus);
            out.put("orderShipped", false);
            out.put("noInventoryWrite", true);
            out.put("note", "缺货关闭只关行不发货：出库单状态保持 " + orderStatus + "，不会被置为已发运");
            return out;
        });
    }

    public Map<String, Object> stockoutPage(Map<String, Object> body) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE c.deleted = 0 ");
        String orderNo = str(body, "orderNo");
        if (StringUtils.hasText(orderNo)) {
            where.append(" AND c.order_no LIKE ? ");
            args.add("%" + orderNo.trim() + "%");
        }
        String reasonCode = str(body, "reasonCode");
        if (StringUtils.hasText(reasonCode)) {
            where.append(" AND c.reason_code = ? ");
            args.add(reasonCode);
        }
        appendScope(where, args, body, "c");
        int total = count("SELECT COUNT(*) FROM wms_stockout_close c" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT c.* FROM wms_stockout_close c" + where
                + " ORDER BY c.created_at DESC, c.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : records) {
            r.put("reasonCodeLabel", REASON_LABELS.getOrDefault(String.valueOf(r.get("reasonCode")), "未知"));
        }
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("appendOnly", true);
        return out;
    }

    // ==================== F-03 查询 ====================

    public Map<String, Object> repickPage(Map<String, Object> body) {
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        String repickNo = str(body, "repickNo");
        if (StringUtils.hasText(repickNo)) {
            where.append(" AND r.repick_no LIKE ? ");
            args.add("%" + repickNo.trim() + "%");
        }
        String orderNo = str(body, "orderNo");
        if (StringUtils.hasText(orderNo)) {
            where.append(" AND r.order_no LIKE ? ");
            args.add("%" + orderNo.trim() + "%");
        }
        String status = str(body, "status");
        if (StringUtils.hasText(status)) {
            if (!STATUSES.contains(status)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "status 必须为 " + String.join("/", STATUSES));
            }
            where.append(" AND r.status = ? ");
            args.add(status);
        }
        String assigneeName = str(body, "assigneeName");
        if (StringUtils.hasText(assigneeName)) {
            where.append(" AND r.assignee_name LIKE ? ");
            args.add("%" + assigneeName.trim() + "%");
        }
        String waveNo = str(body, "waveNo");
        if (StringUtils.hasText(waveNo)) {
            where.append(" AND r.wave_no = ? ");
            args.add(waveNo);
        }
        appendScope(where, args, body, "r");
        int total = count("SELECT COUNT(*) FROM wms_repick_task r" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT r.* FROM wms_repick_task r" + where
                + " ORDER BY r.created_at DESC, r.id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        for (Map<String, Object> r : records) {
            decorate(r);
        }
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("stateMachine", "CREATED → ASSIGNED → DONE；CREATED/ASSIGNED → CANCELLED");
        return out;
    }

    public Map<String, Object> repickDetail(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) {
            String repickNo = str(body, "repickNo");
            if (!StringUtils.hasText(repickNo)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "id 或 repickNo 必填");
            }
            Map<String, Object> row = requireRepick(repickNo);
            id = toLong(row.get("id"));
        }
        return detailOf(id);
    }

    // ==================== 内部工具 ====================

    private Map<String, Object> detailOf(long id) {
        Map<String, Object> row = one("SELECT * FROM wms_repick_task WHERE id = ? AND deleted = 0", id);
        if (row == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "补拣任务不存在：" + id);
        }
        warehouseScopeGuard.assertQueryWarehouse(toLong(row.get("warehouseId")));
        ownerScopeGuard.assertQueryAllowed(toLong(row.get("ownerId")));
        decorate(row);
        Map<String, Object> out = new LinkedHashMap<>(row);
        out.put("pickTask", one("SELECT id, task_no, order_id, item_id, sku_id, location_id, batch_no, task_qty, "
                + "picked_qty, wave_no, status, assignee_id FROM wms_pick_task WHERE id = ? AND deleted = 0",
                toLong(row.get("pickTaskId"))));
        out.put("order", one("SELECT id, order_no, status, warehouse_id, owner_id, customer_id, carrier "
                + "FROM wms_outbound_order WHERE id = ? AND deleted = 0", toLong(row.get("orderId"))));
        out.put("stockoutClose", one("SELECT * FROM wms_stockout_close WHERE repick_id = ? AND deleted = 0 "
                + "ORDER BY created_at DESC LIMIT 1", id));
        out.put("allowedActions", allowedActions(String.valueOf(row.get("status"))));
        return out;
    }

    /** 当前状态允许的前端动作名（供详情页展示可操作按钮） */
    private static List<String> allowedActions(String status) {
        if ("CREATED".equals(status)) {
            return List.of("ASSIGN", "CANCEL", "STOCKOUT_CLOSE");
        }
        if ("ASSIGNED".equals(status)) {
            return List.of("DONE", "CANCEL", "STOCKOUT_CLOSE");
        }
        return List.of();
    }

    /** 当前状态允许跃迁到的目标状态（与 transition 的 target 比对，不是动作名） */
    private static List<String> allowedTargets(String status) {
        if ("CREATED".equals(status)) {
            return List.of("ASSIGNED", "CANCELLED");
        }
        if ("ASSIGNED".equals(status)) {
            return List.of("DONE", "CANCELLED");
        }
        return List.of();
    }

    /** 状态跃迁统一入口：先校验当前态是否允许，再条件 UPDATE 兜并发，返回最新详情。 */
    private Map<String, Object> transition(Map<String, Object> body, String action, String target,
                                           TransitionWriter writer) {
        return write(str(body, "requestId"), action, () -> {
            Map<String, Object> row = requireRepick(str(body, "repickNo"));
            Map<String, Object> order = requireOrder(toLong(row.get("orderId")));
            warehouseScopeGuard.assertWriteWarehouse(toLong(order.get("warehouseId")));
            ownerScopeGuard.assertOwnerAllowed(toLong(order.get("ownerId")));
            String status = String.valueOf(row.get("status"));
            if (!allowedTargets(status).contains(target)) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "非法状态跃迁：" + status + " → " + target + "（补拣任务：" + row.get("repickNo")
                                + "，允许目标状态：" + allowedTargets(status) + "）");
            }
            int n = writer.write(row, str(body, "requestId"));
            if (n != 1) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "非法状态跃迁：补拣任务状态已变化（并发操作），请刷新后重试：" + row.get("repickNo"));
            }
            Map<String, Object> out = detailOf(toLong(row.get("id")));
            out.put("targetStatus", target);
            out.put("noInventoryWrite", true);
            return out;
        });
    }

    @FunctionalInterface
    private interface TransitionWriter {
        int write(Map<String, Object> row, String requestId);
    }

    /** 只读字段白名单：除 shortQty / repickQty 等显式业务入参外的业务字段不接受改写。 */
    private void rejectReadOnlyFields(Map<String, Object> body, String... allowed) {
        List<String> allow = List.of(allowed);
        for (String f : READONLY_FIELDS) {
            if (allow.contains(f)) {
                continue;
            }
            Object v = body.get(f);
            if (v != null && StringUtils.hasText(String.valueOf(v))) {
                throw new BusinessException(BizCode.FIELD_READONLY, "业务字段只读，不接受改写：" + f);
            }
        }
    }

    private void appendScope(StringBuilder where, List<Object> args, Map<String, Object> body, String alias) {
        Long wh = lng(body, "warehouseId");
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND ").append(alias).append(".warehouse_id = ? ");
            args.add(wh);
        } else {
            Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) {
                    where.append(" AND 1 = 0 ");
                } else {
                    where.append(" AND ").append(alias).append(".warehouse_id IN (")
                            .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
        Long ow = lng(body, "ownerId");
        if (ow != null) {
            ownerScopeGuard.assertQueryAllowed(ow);
            where.append(" AND ").append(alias).append(".owner_id = ? ");
            args.add(ow);
        } else {
            Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
            if (allowedOwners != null) {
                if (allowedOwners.isEmpty()) {
                    where.append(" AND 1 = 0 ");
                } else {
                    where.append(" AND ").append(alias).append(".owner_id IN (")
                            .append(allowedOwners.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(") ");
                }
            }
        }
    }

    private Map<String, Object> requirePickTask(Map<String, Object> body) {
        Long pickTaskId = lng(body, "pickTaskId");
        String pickTaskNo = str(body, "pickTaskNo");
        Map<String, Object> task;
        if (pickTaskId != null) {
            task = one("SELECT * FROM wms_pick_task WHERE id = ? AND deleted = 0", pickTaskId);
        } else if (StringUtils.hasText(pickTaskNo)) {
            task = one("SELECT * FROM wms_pick_task WHERE task_no = ? AND deleted = 0", pickTaskNo.trim());
        } else {
            throw new BusinessException(BizCode.BIZ_FAIL, "pickTaskId 或 pickTaskNo 必填");
        }
        if (task == null) {
            throw new BusinessException(BizCode.NOT_FOUND,
                    "拣货任务不存在：" + (pickTaskId != null ? pickTaskId : pickTaskNo));
        }
        return task;
    }

    private Map<String, Object> requireRepick(String repickNo) {
        if (!StringUtils.hasText(repickNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "repickNo 必填");
        }
        Map<String, Object> row = one("SELECT * FROM wms_repick_task WHERE repick_no = ? AND deleted = 0",
                repickNo.trim());
        if (row == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "补拣任务不存在：" + repickNo);
        }
        return row;
    }

    private Map<String, Object> requireOrder(Long orderId) {
        Map<String, Object> order = one("SELECT id, order_no, status, warehouse_id, owner_id, customer_id, carrier "
                + "FROM wms_outbound_order WHERE id = ? AND deleted = 0", orderId);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderId);
        }
        return order;
    }

    private void decorate(Map<String, Object> r) {
        r.put("statusLabel", STATUS_LABELS.getOrDefault(String.valueOf(r.get("status")), "未知"));
        r.put("allowedActions", allowedActions(String.valueOf(r.get("status"))));
        r.put("readonlyFields", READONLY_FIELDS);
    }

    private Map<String, Object> write(String requestId, String action, Supplier<Map<String, Object>> fn) {
        if (!StringUtils.hasText(requestId)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 必填");
        }
        String reqId = requestId.trim();
        Map<String, Object> replay = idempotentService.beginOrReplay(reqId, action, "");
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>(replay);
            out.put("replayed", true);
            return out;
        }
        try {
            Map<String, Object> result = fn.get();
            idempotentService.finish(reqId, result);
            return result;
        } catch (RuntimeException e) {
            try {
                jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", reqId);
            } catch (RuntimeException ignored) {
                // 清理失败不掩盖业务异常
            }
            throw e;
        }
    }

    private int update(String sql, Object... args) {
        return jdbcTemplate.update(sql, args);
    }

    private Object scalar(String sql, Object... args) {
        List<Object> list = jdbcTemplate.queryForList(sql, Object.class, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : normalize(list.get(0));
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(sql, args)) {
            out.add(normalize(r));
        }
        return out;
    }

    private static Map<String, Object> normalize(Map<String, Object> raw) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            String key = camel(e.getKey());
            Object val = e.getValue();
            if (val instanceof BigDecimal d) {
                val = d.stripTrailingZeros().toPlainString();
            } else if (val instanceof Timestamp t) {
                val = t.toLocalDateTime().format(TS_FMT);
            } else if (val instanceof LocalDateTime l) {
                val = l.format(TS_FMT);
            } else if (val instanceof java.sql.Date d2) {
                val = d2.toLocalDate().format(DATE_FMT);
            } else if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                val = String.valueOf(val);
            }
            row.put(key, val);
        }
        return row;
    }

    private static String camel(String s) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') {
                up = true;
            } else if (up) {
                sb.append(Character.toUpperCase(c));
                up = false;
            } else {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static BigDecimal dec(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof BigDecimal d) {
            return d;
        }
        String s = String.valueOf(v).trim();
        if (s.isEmpty()) {
            return null;
        }
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "数量格式非法：" + s);
        }
    }

    private static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return null;
        }
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1
                : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return 10;
        }
        return Math.min(200, Math.max(1, Integer.parseInt(String.valueOf(v).trim())));
    }

    private static Map<String, Object> pageResult(int total, int pageNum, int pageSize,
                                                  List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }
}
