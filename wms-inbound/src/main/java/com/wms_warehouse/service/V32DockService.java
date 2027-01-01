package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V3.2 F-01/F-02：月台档案与预约收货、到货占台、收货完成释放。
 *
 * <p>仅写主库 wms_dock / wms_receipt_appointment；不改入库单既有状态机，只记录到货事实。
 */
@Service
public class V32DockService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    public Map<String, Object> dockPage(Integer pageNum, Integer pageSize, String status, String dockType) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND status=? "); args.add(status.trim()); }
        if (dockType != null && !dockType.isBlank()) { where.append(" AND dock_type=? "); args.add(dockType.trim()); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_dock" + where, Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        return pageOut(jdbcTemplate.queryForList(
                "SELECT * FROM wms_dock" + where + " ORDER BY id LIMIT ? OFFSET ?", args.toArray()), total);
    }

    public Map<String, Object> dockSave(Map<String, Object> body, boolean create) {
        String code = str(body.get("dockCode"));
        String name = requireStr(body, "dockName");
        String type = str(body.get("dockType"));
        if (type == null || type.isBlank()) type = "BOTH";
        Long wh = num(body.get("warehouseId"));
        if (wh == null) throw new BusinessException(BizCode.FIELD_READONLY, "请选择所属仓库");
        List<Map<String, Object>> whRows = jdbcTemplate.queryForList(
                "SELECT id FROM wms_warehouse WHERE id=? AND deleted=0", wh);
        if (whRows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "仓库不存在：" + wh);
        Long id = num(body.get("id"));
        if (create) {
            // 后台编码规则：D001 / D002 ... 自动递增并查重，页面无需手填月台编码
            if (code == null || code.isBlank()) code = nextDockCode();
            id = IdWorker.getId();
            jdbcTemplate.update(
                    "INSERT INTO wms_dock (id, dock_code, dock_name, warehouse_id, dock_type, status, remark, create_by) "
                            + "VALUES (?, ?, ?, ?, ?, 'FREE', ?, ?)",
                    id, code, name, wh, type, str(body.get("remark")), operator());
            return Map.of("id", String.valueOf(id), "dockCode", code, "status", "FREE");
        }
        if (id == null) throw new BusinessException(BizCode.FIELD_READONLY, "修改月台需传 id");
        if (code == null || code.isBlank()) {
            Map<String, Object> old = jdbcTemplate.queryForList(
                    "SELECT dock_code FROM wms_dock WHERE id=? AND deleted=0", id).stream().findFirst().orElse(null);
            code = old == null ? nextDockCode() : String.valueOf(old.get("dock_code"));
        }
        int n = jdbcTemplate.update(
                "UPDATE wms_dock SET dock_code=?, dock_name=?, warehouse_id=?, dock_type=?, remark=?, update_by=? "
                        + "WHERE id=? AND deleted=0 AND status<>'OCCUPIED'",
                code, name, wh, type, str(body.get("remark")), operator(), id);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "月台不存在或占用中不可修改");
        return Map.of("id", String.valueOf(id), "updated", n);
    }

    public Map<String, Object> dockStatus(Long id, String status) {
        if ("DISABLED".equals(status)) {
            int n = jdbcTemplate.update(
                    "UPDATE wms_dock SET status='DISABLED', update_by=? WHERE id=? AND deleted=0 AND status='FREE'",
                    operator(), id);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "月台被占用时不可停用");
        } else if ("FREE".equals(status)) {
            int n = jdbcTemplate.update(
                    "UPDATE wms_dock SET status='FREE', current_appointment_id=NULL, update_by=? "
                            + "WHERE id=? AND deleted=0 AND status='DISABLED'", operator(), id);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅停用月台可恢复空闲");
        } else {
            throw new BusinessException(BizCode.FIELD_READONLY, "不支持的月台状态操作：" + status);
        }
        return Map.of("id", String.valueOf(id), "status", status);
    }

    public Map<String, Object> appointmentPage(Integer pageNum, Integer pageSize, String status, Long inboundOrderId) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND status=? "); args.add(status.trim()); }
        if (inboundOrderId != null) { where.append(" AND inbound_order_id=? "); args.add(inboundOrderId); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_receipt_appointment" + where,
                Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        return pageOut(jdbcTemplate.queryForList(
                "SELECT * FROM wms_receipt_appointment" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray()), total);
    }

    public Map<String, Object> appointmentCreate(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        List<Map<String, Object>> replay = jdbcTemplate.queryForList(
                "SELECT * FROM wms_receipt_appointment WHERE request_id=? AND deleted=0 LIMIT 1", requestId);
        if (!replay.isEmpty()) {
            Map<String, Object> out = stringifyIds(replay.get(0));
            out.put("replayed", true);
            return out;
        }
        Long inboundOrderId = num(body.get("inboundOrderId"));
        if (inboundOrderId == null) throw new BusinessException(BizCode.FIELD_READONLY, "inboundOrderId 不能为空");
        Integer dup = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_receipt_appointment WHERE deleted=0 AND inbound_order_id=? "
                        + "AND status NOT IN ('CANCELLED','DONE')", Integer.class, inboundOrderId);
        if (dup != null && dup > 0) throw new BusinessException(BizCode.FIELD_READONLY, "该入库单已有有效预约");
        List<Map<String, Object>> order = jdbcTemplate.queryForList(
                "SELECT order_no FROM wms_inbound_order WHERE id=? AND deleted=0", inboundOrderId);
        if (order.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "入库单不存在：" + inboundOrderId);
        Long id = IdWorker.getId();
        String no = "AP-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%06d", Math.abs(id % 1000000));
        jdbcTemplate.update(
                "INSERT INTO wms_receipt_appointment (id, appoint_no, inbound_order_id, inbound_order_no, "
                        + "supplier_id, vehicle_no, dock_id, expected_arrive, status, request_id, remark, create_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'BOOKED', ?, ?, ?)",
                id, no, inboundOrderId, str(order.get(0).get("order_no")), num(body.get("supplierId")),
                str(body.get("vehicleNo")), num(body.get("dockId")), body.get("expectedArrive"),
                requestId, str(body.get("remark")), operator());
        return Map.of("id", String.valueOf(id), "appointNo", no, "status", "BOOKED");
    }

    /** 到货登记：条件 UPDATE 占月台，保证并发仅 1 次成功；与预约状态同事务。 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> arrive(Long id, Map<String, Object> body) {
        Map<String, Object> row = requireAppointment(id);
        if (!"BOOKED".equals(str(row.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仅已预约单据可到货登记");
        }
        Long dockId = num(body.get("dockId"));
        if (dockId == null) dockId = num(row.get("dock_id"));
        if (dockId == null) throw new BusinessException(BizCode.FIELD_READONLY, "到货登记必须指定月台");
        int occupied = jdbcTemplate.update(
                "UPDATE wms_dock SET status='OCCUPIED', current_appointment_id=?, update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='FREE' AND dock_type IN ('RECEIVE','BOTH')",
                id, operator(), dockId);
        if (occupied != 1) throw new BusinessException(BizCode.FIELD_READONLY, "月台已被占用");
        int updated = jdbcTemplate.update(
                "UPDATE wms_receipt_appointment SET status='ARRIVED', dock_id=?, actual_arrive=NOW(), vehicle_no=COALESCE(?, vehicle_no), "
                        + "update_by=? WHERE id=? AND deleted=0 AND status='BOOKED'",
                dockId, str(body.get("vehicleNo")), operator(), id);
        if (updated != 1) throw new BusinessException(BizCode.FIELD_READONLY, "预约状态已变化，请刷新后重试");
        return Map.of("id", String.valueOf(id), "status", "ARRIVED", "dockId", String.valueOf(dockId), "dockStatus", "OCCUPIED");
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> appointmentAction(Long id, String action, Map<String, Object> body) {
        if ("arrive".equals(action)) return arrive(id, body);
        Map<String, Object> row = requireAppointment(id);
        String status = str(row.get("status"));
        Long dockId = num(row.get("dock_id"));
        String to;
        boolean releaseDock = false;
        switch (action) {
            case "receiving" -> {
                if (!"ARRIVED".equals(status)) throw new BusinessException(BizCode.FIELD_READONLY, "仅已到货单据可开始收货");
                to = "RECEIVING";
            }
            case "done" -> {
                if (!"RECEIVING".equals(status) && !"ARRIVED".equals(status)) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "仅收货中/已到货单据可完成");
                }
                to = "DONE";
                releaseDock = true;
            }
            case "cancel" -> {
                if ("DONE".equals(status)) throw new BusinessException(BizCode.FIELD_READONLY, "已完成预约不可取消");
                to = "CANCELLED";
                releaseDock = true;
            }
            default -> throw new BusinessException(BizCode.FIELD_READONLY, "未知预约动作：" + action);
        }
        int n = jdbcTemplate.update(
                "UPDATE wms_receipt_appointment SET status=?, update_by=? WHERE id=? AND deleted=0 AND status=?",
                to, operator(), id, status);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "预约状态已变化，请刷新后重试");
        if (releaseDock && dockId != null) {
            jdbcTemplate.update(
                    "UPDATE wms_dock SET status='FREE', current_appointment_id=NULL, update_by=? "
                            + "WHERE id=? AND current_appointment_id=?", operator(), dockId, id);
        }
        return Map.of("id", String.valueOf(id), "status", to, "dockStatus", releaseDock ? "FREE" : "OCCUPIED");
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

    private Map<String, Object> requireAppointment(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_receipt_appointment WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "预约单不存在：" + id);
        return rows.get(0);
    }

    /** 月台编码后台规则：D001 起顺序递增，跳过已用编码（含海关/历史编码）。 */
    private String nextDockCode() {
        Set<String> used = new HashSet<>(jdbcTemplate.queryForList(
                "SELECT dock_code FROM wms_dock WHERE deleted=0", String.class));
        for (int i = 1; i <= 9999; i++) {
            String candidate = String.format("D%03d", i);
            if (!used.contains(candidate)) return candidate;
        }
        return "D-" + IdWorker.getId();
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

    @SuppressWarnings("unchecked")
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
