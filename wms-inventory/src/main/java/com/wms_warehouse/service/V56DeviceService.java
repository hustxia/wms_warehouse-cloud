package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.wms_warehouse.service.V56Support.*;

/**
 * V5.6 设备档案与利用率（M1-16 / M13-9；模拟口径，零库存写）。
 */
@Service
public class V56DeviceService {

    @Autowired
    private V56Support s;

    public Map<String, Object> deviceCreate(Map<String, Object> b) {
        String code = str(b, "deviceCode");
        String name = str(b, "deviceName");
        String type = str(b, "deviceType");
        Long warehouseId = lng(b, "warehouseId");
        Long locationId = lng(b, "locationId");
        String connectionType = str(b, "connectionType");
        String address = str(b, "address");
        String protocolCode = str(b, "protocolCode");
        String remark = str(b, "remark");
        requireEnum(type, DEVICE_TYPES, "deviceType");
        if (!StringUtils.hasText(code) || !StringUtils.hasText(name)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "deviceCode/deviceName 必填");
        }
        if (warehouseId == null) throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId 必填");
        if (connectionType == null) connectionType = "SIMULATED";
        requireEnum(connectionType, CONNECTION_TYPES, "connectionType");
        s.requireWarehouseScope(warehouseId);
        s.requireLocationInWarehouse(locationId, warehouseId, "安装库位");
        final String fConn = connectionType;
        return s.idempotent(str(b, "requestId"), "V56_DEVICE_CREATE", () -> {
            if (s.count("SELECT COUNT(*) FROM wms_device WHERE device_code = ? AND deleted = 0", code) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "设备编码已存在：" + code);
            }
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_device
                      (id, device_code, device_name, device_type, warehouse_id, location_id,
                       connection_type, address, protocol_code, status, simulated, last_heartbeat,
                       remark, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ONLINE', 1, NOW(), ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, code, name, type, warehouseId, locationId, fConn, address,
                    protocolCode, remark, str(b, "requestId"), operator(), operator());
            return Map.of("id", String.valueOf(id), "deviceCode", code, "deviceType", type,
                    "status", "ONLINE", "simulated", true);
        });
    }

    public Map<String, Object> deviceStatus(Map<String, Object> b) {
        Long deviceId = lng(b, "deviceId");
        String status = str(b, "status");
        requireEnum(status, DEVICE_STATUSES, "status");
        if (deviceId == null) throw new BusinessException(BizCode.BIZ_FAIL, "deviceId 必填");
        // 状态切换本身必须能把 DISABLED 恢复为 ONLINE，不能走 requireDevice 的停用拦截
        Map<String, Object> dev = s.one("SELECT * FROM wms_device WHERE id = ? AND deleted = 0", deviceId);
        if (dev == null) throw new BusinessException(BizCode.NOT_FOUND, "设备不存在：" + deviceId);
        s.requireWarehouseScope(toLong(dev.get("warehouseId")));
        return s.idempotent(str(b, "requestId"), "V56_DEVICE_STATUS", () -> {
            s.transition("wms_device", deviceId, str(dev, "status"), status,
                    "last_heartbeat = CASE WHEN ? = 'ONLINE' THEN NOW() ELSE last_heartbeat END", status);
            return Map.of("deviceId", String.valueOf(deviceId), "status", status);
        });
    }

    public Map<String, Object> devicePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendScope(where, args, "warehouse_id", true);
        s.appendText(where, args, "device_code", str(b, "deviceCode"), true);
        s.appendText(where, args, "device_name", str(b, "deviceName"), true);
        s.appendText(where, args, "device_type", str(b, "deviceType"), false);
        s.appendText(where, args, "status", str(b, "status"), false);
        return s.queryPage("wms_device", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> deviceDetail(String deviceId) {
        if (!StringUtils.hasText(deviceId)) throw new BusinessException(BizCode.BIZ_FAIL, "deviceId 必填");
        Map<String, Object> d = s.one("SELECT * FROM wms_device WHERE id = ? AND deleted = 0", Long.valueOf(deviceId.trim()));
        if (d == null) throw new BusinessException(BizCode.NOT_FOUND, "设备不存在：" + deviceId);
        java.util.Set<Long> allowed = s.warehouseScopeGuard.allowedOrNull();
        if (allowed != null && !allowed.contains(toLong(d.get("warehouseId")))) {
            throw new BusinessException(com.wms_warehouse.common.result.ResultCode.FORBIDDEN.getCode(),
                    "无权访问该仓库数据");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("device", s.rows("SELECT * FROM wms_device WHERE id = ? AND deleted = 0", Long.valueOf(deviceId.trim())).get(0));
        out.put("usageLogs", s.rows("SELECT * FROM wms_device_usage_log WHERE device_id = ? ORDER BY id DESC LIMIT 50",
                Long.valueOf(deviceId.trim())));
        return out;
    }

    public Map<String, Object> printers(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE p.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        s.appendScope(where, args, "p.warehouse_id", true);
        s.appendText(where, args, "p.printer_code", str(b, "printerCode"), true);
        return s.querySelectedPage(
                "p.id, p.printer_code, p.printer_name, p.warehouse_id, p.printer_type, p.connection_type, "
                        + "p.address, p.is_default, p.status, p.remark, p.device_id, d.device_code",
                "wms_printer p LEFT JOIN wms_device d ON d.id = p.device_id AND d.deleted = 0",
                where.toString(), args, "p.id DESC", b);
    }

    public Map<String, Object> usageLog(Map<String, Object> b) {
        Long deviceId = lng(b, "deviceId");
        String taskType = str(b, "taskType");
        String taskNo = str(b, "taskNo");
        int durationSec = intOf(b, "durationSec", 0);
        requireEnum(taskType, USAGE_TASK_TYPES, "taskType");
        if (deviceId == null || !StringUtils.hasText(taskNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "deviceId/taskNo 必填");
        }
        Map<String, Object> dev = s.requireDevice(deviceId, null, false);
        s.requireWarehouseScope(toLong(dev.get("warehouseId")));
        final int fDur = durationSec;
        final String fBiz = str(b, "bizNo");
        final String fCode = str(dev, "deviceCode");
        return s.idempotent(str(b, "requestId"), "V56_USAGE_LOG", () -> {
            s.recordUsage(deviceId, fCode, taskType, taskNo, fBiz, fDur);
            return Map.of("deviceId", String.valueOf(deviceId), "taskType", taskType,
                    "taskNo", taskNo, "durationSec", fDur);
        });
    }

    public Map<String, Object> utilization(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        s.appendScope(where, args, "warehouse_id", true);
        s.appendText(where, args, "device_type", str(b, "deviceType"), false);
        s.appendText(where, args, "status", str(b, "status"), false);
        List<Map<String, Object>> devices = s.rows("SELECT * FROM wms_device" + where + " ORDER BY id", args.toArray());
        int enabled = 0, online = 0;
        for (Map<String, Object> d : devices) {
            if (!"DISABLED".equals(str(d, "status"))) {
                enabled++;
                if ("ONLINE".equals(str(d, "status"))) online++;
            }
        }
        StringBuilder uw = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> uargs = new ArrayList<>();
        if (lng(b, "warehouseId") != null || str(b, "deviceType") != null) {
            uw.append(" AND device_id IN (SELECT id FROM wms_device d WHERE d.deleted = 0 ");
            List<Object> dargs = new ArrayList<>();
            if (lng(b, "warehouseId") != null) {
                s.requireWarehouseScope(lng(b, "warehouseId"));
                uw.append(" AND d.warehouse_id = ? ");
                dargs.add(lng(b, "warehouseId"));
            }
            s.appendText(uw, dargs, "d.device_type", str(b, "deviceType"), false);
            uw.append(") ");
            uargs.addAll(dargs);
        } else {
            java.util.Set<Long> allowed = s.warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) {
                    uw.append(" AND 1 = 0 ");
                } else {
                    uw.append(" AND device_id IN (SELECT id FROM wms_device WHERE warehouse_id IN (")
                            .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(",")))
                            .append(")) ");
                }
            }
        }
        s.appendText(uw, uargs, "task_type", str(b, "taskType"), false);
        List<Map<String, Object>> usage = s.rows("SELECT * FROM wms_device_usage_log" + uw, uargs.toArray());
        int taskCount = usage.size();
        long totalSec = 0;
        Map<String, Integer> countByDevice = new LinkedHashMap<>();
        Map<String, Long> secByDevice = new LinkedHashMap<>();
        for (Map<String, Object> u : usage) {
            long sec = u.get("durationSec") == null ? 0 : ((Number) u.get("durationSec")).longValue();
            totalSec += sec;
            String key = String.valueOf(u.get("deviceId"));
            countByDevice.merge(key, 1, Integer::sum);
            secByDevice.merge(key, sec, Long::sum);
        }
        List<Map<String, Object>> byDevice = new ArrayList<>();
        for (Map<String, Object> d : devices) {
            String key = String.valueOf(d.get("id"));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("deviceId", key);
            row.put("deviceCode", str(d, "deviceCode"));
            row.put("deviceName", str(d, "deviceName"));
            row.put("deviceType", str(d, "deviceType"));
            row.put("status", str(d, "status"));
            row.put("taskCount", countByDevice.getOrDefault(key, 0));
            row.put("durationSec", secByDevice.getOrDefault(key, 0L));
            byDevice.add(row);
        }
        int usedDevices = (int) byDevice.stream().filter(r -> ((Integer) r.get("taskCount")) > 0).count();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalDeviceCount", devices.size());
        out.put("enabledDeviceCount", enabled);
        out.put("onlineDeviceCount", online);
        out.put("activeDeviceCount", usedDevices);
        out.put("onlineRate", enabled == 0 ? BigDecimal.ZERO.setScale(2)
                : BigDecimal.valueOf(online * 100.0 / enabled).setScale(2, BigDecimal.ROUND_HALF_UP));
        out.put("utilizationRate", enabled == 0 ? BigDecimal.ZERO.setScale(2)
                : BigDecimal.valueOf(usedDevices * 100.0 / enabled).setScale(2, BigDecimal.ROUND_HALF_UP));
        out.put("taskCount", taskCount);
        out.put("totalDurationSec", totalSec);
        out.put("byDevice", byDevice);
        return out;
    }
}
