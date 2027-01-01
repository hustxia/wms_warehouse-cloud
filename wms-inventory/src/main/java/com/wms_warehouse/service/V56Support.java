package com.wms_warehouse.service;

import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V5.6 行业扩展与硬件：服务公共支撑（JDBC 访问、幂等、范围守卫、状态跃迁、分页与格式化）。
 *
 * <p>本版零库存写：所有新表在主库 wms_warehouse；服务不加 @DS / @Transactional。
 * 读库存仅用于 2D 库位图展示，显式 {@code wms_inventory.wms_inventory} schema 前缀。
 */
@Component
public class V56Support {

    public static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    public static final List<String> DEVICE_TYPES = List.of(
            "PRINTER", "SCALE", "RFID_READER", "VOICE", "PTL_CONTROLLER", "PTL_TAG", "TEMP_SENSOR", "HANDHELD");
    public static final List<String> CONNECTION_TYPES = List.of("USB", "NET", "SERIAL", "SIMULATED");
    public static final List<String> DEVICE_STATUSES = List.of("ONLINE", "OFFLINE", "DISABLED");
    public static final List<String> VOICE_STATUSES = List.of("CREATED", "IN_PROGRESS", "DONE", "CANCELLED");
    public static final List<String> VOICE_STEP_STATUSES = List.of("PENDING", "CONFIRMED", "SKIPPED");
    public static final List<String> PTL_STATUSES = List.of("IDLE", "LIT", "CONFIRMED", "OFFLINE");
    public static final List<String> PTL_SIGNALS = List.of("LIGHT", "CONFIRM", "OFF");
    public static final List<String> RFID_ACTIONS = List.of("READ", "WRITE");
    public static final List<String> USAGE_TASK_TYPES = List.of("VOICE", "PTL", "RFID", "SCALE", "SORT", "TEMP", "PRINT");
    public static final List<String> SORT_STATUSES = List.of("CREATED", "SORTING", "DONE", "CANCELLED");
    public static final List<String> TEMP_ZONES = List.of("CHILL", "FROZEN");
    public static final List<String> HAZMAT_CLASSES = List.of("FLAMMABLE", "CORROSIVE", "TOXIC", "OXIDIZER", "OTHER");
    public static final List<String> REPORT_CATEGORIES = List.of("INVENTORY", "OUTBOUND", "INBOUND", "FINANCE", "CUSTOM");
    public static final List<String> EXPORT_FORMATS = List.of("CSV", "XLSX");

    @Autowired
    public JdbcTemplate jdbcTemplate;
    @Autowired
    public OwnerScopeGuard ownerScopeGuard;
    @Autowired
    public WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    public InventoryCoreService inventoryCoreService;
    @Autowired
    public WmsIdempotentService idempotentService;

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("deviceTypes", DEVICE_TYPES);
        enums.put("connectionTypes", CONNECTION_TYPES);
        enums.put("deviceStatuses", DEVICE_STATUSES);
        enums.put("usageTaskTypes", USAGE_TASK_TYPES);
        enums.put("voiceStatuses", VOICE_STATUSES);
        enums.put("voiceStepStatuses", VOICE_STEP_STATUSES);
        enums.put("ptlStatuses", PTL_STATUSES);
        enums.put("ptlSignals", PTL_SIGNALS);
        enums.put("rfidActions", RFID_ACTIONS);
        enums.put("sortStatuses", SORT_STATUSES);
        enums.put("tempZones", TEMP_ZONES);
        enums.put("hazmatClasses", HAZMAT_CLASSES);
        enums.put("reportCategories", REPORT_CATEGORIES);
        enums.put("exportFormats", EXPORT_FORMATS);
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) {
            owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        }
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) {
            warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        }
        out.put("warehouses", warehouses);
        out.put("locations", rows("""
                SELECT l.id, l.location_code, l.warehouse_id, l.zone_id, l.row_no, l.col_no, l.layer_no,
                       l.temp_zone, l.max_capacity, l.status
                FROM wms_location l WHERE l.deleted = 0 ORDER BY l.warehouse_id, l.row_no, l.col_no, l.layer_no, l.id
                """));
        out.put("skus", rows("SELECT id, sku_code, sku_name, temp_zone FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        out.put("simulatedOnly", true);
        return out;
    }

    /** 校验设备在册且启用（在线或离线均可读，停用拒绝）。 */
    public Map<String, Object> requireDevice(Long deviceId, String expectedType, boolean requireOnline) {
        if (deviceId == null) throw new BusinessException(BizCode.BIZ_FAIL, "deviceId 必填");
        Map<String, Object> d = one("SELECT * FROM wms_device WHERE id = ? AND deleted = 0", deviceId);
        if (d == null) throw new BusinessException(BizCode.NOT_FOUND, "设备不存在：" + deviceId);
        if ("DISABLED".equals(str(d, "status"))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "设备已停用：" + deviceId);
        }
        if (requireOnline && !"ONLINE".equals(str(d, "status"))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "设备不在线：" + deviceId);
        }
        if (StringUtils.hasText(expectedType) && !expectedType.equals(str(d, "deviceType"))) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "设备类型不符，要求 " + expectedType + "，实际 " + str(d, "deviceType"));
        }
        return d;
    }

    public void requireWarehouseScope(Long warehouseId) {
        if (warehouseId != null) warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        else warehouseScopeGuard.allowedOrNull();
    }

    public void requireLocationInWarehouse(Long locationId, Long warehouseId, String label) {
        if (locationId == null) return;
        if (count("SELECT COUNT(*) FROM wms_location WHERE id = ? AND warehouse_id = ? AND deleted = 0",
                locationId, warehouseId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, label + "不属于指定仓库：" + locationId);
        }
    }

    public void requireSku(Long skuId) {
        if (skuId != null && count("SELECT COUNT(*) FROM wms_sku WHERE id = ? AND deleted = 0", skuId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
        }
    }

    /** 条件跃迁（影响行数 = 1，否则 40001）。 */
    public void transition(String table, Long id, String expect, String next, String extraSet, Object... extraArgs) {
        StringBuilder sql = new StringBuilder("UPDATE ").append(table).append(" SET status = ? ");
        List<Object> args = new ArrayList<>();
        args.add(next);
        if (StringUtils.hasText(extraSet)) {
            sql.append(", ").append(extraSet).append(" ");
            args.addAll(Arrays.asList(extraArgs));
        }
        sql.append(", update_by = ?, update_time = NOW() WHERE id = ? AND status = ? AND deleted = 0");
        args.add(operator());
        args.add(id);
        args.add(expect);
        if (jdbcTemplate.update(sql.toString(), args.toArray()) != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "状态跃迁被拒：" + expect + " → " + next + "（单据不存在或已被其他操作处理）");
        }
    }

    public <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay = StringUtils.hasText(requestId)
                ? idempotentService.beginOrReplay(requestId.trim(), action, "") : null;
        if (replay != null) {
            @SuppressWarnings("unchecked")
            T r = (T) replay;
            return r;
        }
        try {
            Map<String, Object> result = body.get();
            if (StringUtils.hasText(requestId)) idempotentService.finish(requestId.trim(), result);
            @SuppressWarnings("unchecked")
            T r = (T) result;
            return r;
        } catch (RuntimeException e) {
            if (StringUtils.hasText(requestId)) {
                try {
                    jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", requestId.trim());
                } catch (RuntimeException ignored) {
                    // 清理失败不掩盖业务异常
                }
            }
            throw e;
        }
    }

    /** 记录设备工时（仅当 taskNo 未登记时写一次，重放不重复计数）。 */
    public void recordUsage(Long deviceId, String deviceCode, String taskType, String taskNo,
                            String bizNo, int durationSec) {
        if (count("SELECT COUNT(*) FROM wms_device_usage_log WHERE device_id = ? AND task_type = ? AND task_no = ?",
                deviceId, taskType, taskNo) > 0) return;
        LocalDateTime end = LocalDateTime.now();
        LocalDateTime start = end.minusSeconds(Math.max(0, durationSec));
        jdbcTemplate.update("""
                INSERT INTO wms_device_usage_log
                  (id, device_id, device_code, task_type, task_no, biz_no, start_time, end_time,
                   duration_sec, operator, operated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                """, com.baomidou.mybatisplus.core.toolkit.IdWorker.getId(), deviceId, deviceCode,
                taskType, taskNo, bizNo, start, end, Math.max(0, durationSec), operator());
    }

    public void appendScope(StringBuilder where, List<Object> args, String col, boolean query) {
        Set<Long> allowed = query ? warehouseScopeGuard.allowedOrNull() : warehouseScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    public void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        if (!StringUtils.hasText(v)) return;
        where.append(" AND ").append(col);
        if (like) {
            where.append(" LIKE ? ");
            args.add("%" + v.trim() + "%");
        } else {
            where.append(" = ? ");
            args.add(v.trim());
        }
    }

    public Map<String, Object> pageResult(int total, int pageNum, int pageSize, List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    public Map<String, Object> queryPage(String table, String whereSql, List<Object> args,
                                         String orderBy, Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ").append(whereSql == null ? "" : whereSql);
        List<Object> all = args == null ? new ArrayList<>() : new ArrayList<>(args);
        Integer cnt = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + where, Integer.class, all.toArray());
        int total = cnt == null ? 0 : cnt;
        all.add(pageSize);
        all.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT * FROM " + table + where
                + " ORDER BY " + (StringUtils.hasText(orderBy) ? orderBy : "id DESC") + " LIMIT ? OFFSET ?", all.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    /** 只追加日志表分页（无 deleted 列；whereSql 需自带 WHERE 关键字）。 */
    public Map<String, Object> queryAppendPage(String table, String whereSql, List<Object> args,
                                               String orderBy, Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        StringBuilder where = new StringBuilder(StringUtils.hasText(whereSql) ? whereSql : " WHERE 1 = 1 ");
        List<Object> all = args == null ? new ArrayList<>() : new ArrayList<>(args);
        Integer cnt = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + where, Integer.class, all.toArray());
        int total = cnt == null ? 0 : cnt;
        all.add(pageSize);
        all.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT * FROM " + table + where
                + " ORDER BY " + (StringUtils.hasText(orderBy) ? orderBy : "id DESC") + " LIMIT ? OFFSET ?", all.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    /** 指定 SELECT 列的分页（whereSql 需自带 WHERE 关键字）。 */
    public Map<String, Object> querySelectedPage(String selectSql, String fromSql, String whereSql,
                                                 List<Object> args, String orderBy, Map<String, Object> body) {
        int pageNum = pageNum(body);
        int pageSize = pageSize(body);
        StringBuilder where = new StringBuilder(StringUtils.hasText(whereSql) ? whereSql : " WHERE 1 = 1 ");
        List<Object> all = args == null ? new ArrayList<>() : new ArrayList<>(args);
        Integer cnt = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + fromSql + where, Integer.class, all.toArray());
        int total = cnt == null ? 0 : cnt;
        all.add(pageSize);
        all.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> records = rows("SELECT " + selectSql + " FROM " + fromSql + where
                + " ORDER BY " + (StringUtils.hasText(orderBy) ? orderBy : "id DESC") + " LIMIT ? OFFSET ?", all.toArray());
        return pageResult(total, pageNum, pageSize, records);
    }

    public int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    public Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = rows(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 统一 camelCase 键并把 id / *Id 转字符串（雪花 ID 全程字符串）。 */
    public List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> raw = jdbcTemplate.queryForList(sql, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object val = e.getValue();
                if (val != null && ("id".equals(key) || key.endsWith("Id"))) val = String.valueOf(val);
                row.put(key, val);
            }
            out.add(row);
        }
        return out;
    }

    public static String camel(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') up = true;
            else if (up) { sb.append(Character.toUpperCase(c)); up = false; }
            else sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    public static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    public static String operator() {
        String u = com.wms_warehouse.common.context.UserContext.getUsername();
        return u == null ? "system" : u;
    }

    public static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    public static String strOrEmpty(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    public static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    public static BigDecimal dec(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return new BigDecimal(String.valueOf(v).trim());
    }

    public static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    public static int intOf(Map<String, Object> b, String key, int def) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return def;
        return Integer.parseInt(String.valueOf(v).trim());
    }

    public static int pageNum(Map<String, Object> b) {
        return Math.max(1, intOf(b, "pageNum", 1));
    }

    public static int pageSize(Map<String, Object> b) {
        return Math.min(200, Math.max(1, intOf(b, "pageSize", 10)));
    }

    public static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
    }

    public static void requireEnum(String val, List<String> allowed, String label) {
        if (!allowed.contains(val)) throw new BusinessException(BizCode.BIZ_FAIL, label + " 必须为 " + allowed);
    }

    public static void requirePositive(BigDecimal v, String label) {
        if (v == null || v.signum() <= 0) throw new BusinessException(BizCode.BIZ_FAIL, label + " 必须大于 0");
    }

    public static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? Map.of() : b;
    }
}
