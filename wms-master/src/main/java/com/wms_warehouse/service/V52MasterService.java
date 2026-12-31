package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V5.2 主数据基座：供应商 / 客户 / 承运商 / 包装单位 / 班组 / 人员 + 库位温区与隔离校验。
 *
 * <p>六类档案是全局主数据（不做货主隔离）；表都在主库 wms_warehouse，
 * 本服务不写库存、不加 @DS/@Transactional（跨库禁令见 dev-doc 速查 #27）。
 * 所有 Long 主键出参一律字符串（雪花/自增 ID 混用，前端 JS 只有 53 位精度）。
 */
@Service
public class V52MasterService {

    private static final Set<String> SERVICE_LEVELS = Set.of("STANDARD", "EXPRESS", "SAME_DAY");
    private static final Set<String> TEMP_ZONES = Set.of("NORMAL", "CHILL", "FROZEN", "HAZMAT");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    // ==================== 元数据 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tempZones", List.of("NORMAL", "CHILL", "FROZEN", "HAZMAT"));
        out.put("serviceLevels", List.of("STANDARD", "EXPRESS", "SAME_DAY"));
        out.put("suppliers", rows("SELECT id, supplier_code, supplier_name, status FROM wms_supplier WHERE deleted = 0 ORDER BY id"));
        out.put("customers", rows("SELECT id, customer_code, customer_name, status FROM wms_customer WHERE deleted = 0 ORDER BY id"));
        out.put("carriers", rows("SELECT id, carrier_code, carrier_name, service_level, status FROM wms_carrier WHERE deleted = 0 ORDER BY id"));
        out.put("packUnits", rows("SELECT id, unit_code, unit_name, base_unit, conv_rate, status FROM wms_pack_unit WHERE deleted = 0 ORDER BY id"));
        out.put("teams", rows("SELECT id, team_code, team_name, leader, status FROM wms_team WHERE deleted = 0 ORDER BY id"));
        return out;
    }

    // ==================== 六类主数据：分页 ====================

    public Map<String, Object> page(String res, Map<String, Object> body) {
        String table;
        String codeCol;
        String kwCols;
        switch (res) {
            case "supplier" -> { table = "wms_supplier"; codeCol = "supplier_code"; kwCols = "supplier_code, supplier_name, contact, phone"; }
            case "customer" -> { table = "wms_customer"; codeCol = "customer_code"; kwCols = "customer_code, customer_name, contact, phone"; }
            case "carrier" -> { table = "wms_carrier"; codeCol = "carrier_code"; kwCols = "carrier_code, carrier_name, contact, phone, service_level"; }
            case "pack-unit" -> { table = "wms_pack_unit"; codeCol = "unit_code"; kwCols = "unit_code, unit_name, base_unit"; }
            case "team" -> { table = "wms_team"; codeCol = "team_code"; kwCols = "team_code, team_name, leader"; }
            case "staff" -> { table = "wms_staff"; codeCol = "staff_no"; kwCols = "staff_no, staff_name, phone"; }
            default -> throw new BusinessException(BizCode.BIZ_FAIL, "未知主数据资源：" + res);
        }
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        String keyword = str(body, "keyword");
        if (StringUtils.hasText(keyword)) {
            where.append(" AND ( ");
            String[] cols = kwCols.split(",");
            for (int i = 0; i < cols.length; i++) {
                if (i > 0) where.append(" OR ");
                where.append(cols[i].trim()).append(" LIKE ? ");
                args.add("%" + keyword.trim() + "%");
            }
            where.append(" ) ");
        }
        if (body.get("status") != null && StringUtils.hasText(String.valueOf(body.get("status")))) {
            where.append(" AND status = ? ");
            args.add(Integer.parseInt(String.valueOf(body.get("status"))));
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> records = rows(
                "SELECT * FROM " + table + where + " ORDER BY id DESC LIMIT ?, ?", pageArgs.toArray());
        // 人员补班组名
        if ("staff".equals(res)) {
            Map<String, String> teamNames = new LinkedHashMap<>();
            for (Map<String, Object> t : rows("SELECT id, team_name FROM wms_team WHERE deleted = 0")) {
                teamNames.put(String.valueOf(t.get("id")), String.valueOf(t.get("teamName")));
            }
            for (Map<String, Object> r : records) {
                Object tid = r.get("teamId");
                r.put("teamName", tid == null ? null : teamNames.get(String.valueOf(tid)));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    // ==================== 六类主数据：保存 ====================

    public Map<String, Object> save(String res, Map<String, Object> b) {
        Long id = lng(b, "id");
        String op = operator();
        switch (res) {
            case "supplier" -> {
                String code = req(b, "supplierCode", "供应商编码");
                String name = req(b, "supplierName", "供应商名称");
                assertUnique("wms_supplier", "supplier_code", code, id, "供应商编码已存在：" + code);
                Integer status = statusOf(b);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("supplier_code", code);
                v.put("supplier_name", name);
                v.put("contact", str(b, "contact"));
                v.put("phone", str(b, "phone"));
                v.put("address", str(b, "address"));
                v.put("status", status);
                v.put("remark", str(b, "remark"));
                return persist("wms_supplier", id, v, op, Map.of("supplierCode", code));
            }
            case "customer" -> {
                String code = req(b, "customerCode", "客户编码");
                String name = req(b, "customerName", "客户名称");
                assertUnique("wms_customer", "customer_code", code, id, "客户编码已存在：" + code);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("customer_code", code);
                v.put("customer_name", name);
                v.put("contact", str(b, "contact"));
                v.put("phone", str(b, "phone"));
                v.put("address", str(b, "address"));
                v.put("status", statusOf(b));
                v.put("remark", str(b, "remark"));
                return persist("wms_customer", id, v, op, Map.of("customerCode", code));
            }
            case "carrier" -> {
                String code = req(b, "carrierCode", "承运商编码");
                String name = req(b, "carrierName", "承运商名称");
                String level = str(b, "serviceLevel");
                if (StringUtils.hasText(level) && !SERVICE_LEVELS.contains(level)) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "serviceLevel 仅支持 STANDARD/EXPRESS/SAME_DAY");
                }
                assertUnique("wms_carrier", "carrier_code", code, id, "承运商编码已存在：" + code);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("carrier_code", code);
                v.put("carrier_name", name);
                v.put("contact", str(b, "contact"));
                v.put("phone", str(b, "phone"));
                v.put("service_level", level);
                v.put("status", statusOf(b));
                v.put("remark", str(b, "remark"));
                return persist("wms_carrier", id, v, op, Map.of("carrierCode", code));
            }
            case "pack-unit" -> {
                String code = req(b, "unitCode", "单位编码");
                String name = req(b, "unitName", "单位名称");
                String baseUnit = req(b, "baseUnit", "基本单位");
                BigDecimal rate = dec(b, "convRate");
                if (rate == null || rate.signum() <= 0) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "换算率必须大于 0");
                }
                if (baseUnit.equals(name) && rate.compareTo(BigDecimal.ONE) != 0) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "基本单位自身的换算率必须为 1");
                }
                assertUnique("wms_pack_unit", "unit_code", code, id, "单位编码已存在：" + code);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("unit_code", code);
                v.put("unit_name", name);
                v.put("base_unit", baseUnit);
                v.put("conv_rate", rate);
                v.put("status", statusOf(b));
                v.put("remark", str(b, "remark"));
                return persist("wms_pack_unit", id, v, op, Map.of("unitCode", code));
            }
            case "team" -> {
                String code = req(b, "teamCode", "班组编码");
                String name = req(b, "teamName", "班组名称");
                assertUnique("wms_team", "team_code", code, id, "班组编码已存在：" + code);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("team_code", code);
                v.put("team_name", name);
                v.put("leader", str(b, "leader"));
                v.put("status", statusOf(b));
                v.put("remark", str(b, "remark"));
                return persist("wms_team", id, v, op, Map.of("teamCode", code));
            }
            case "staff" -> {
                String no = req(b, "staffNo", "工号");
                String name = req(b, "staffName", "姓名");
                Long teamId = lng(b, "teamId");
                if (teamId != null) {
                    Integer c = jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM wms_team WHERE id = ? AND deleted = 0", Integer.class, teamId);
                    if (c == null || c == 0) {
                        throw new BusinessException(BizCode.BIZ_FAIL, "班组不存在：" + teamId);
                    }
                }
                assertUnique("wms_staff", "staff_no", no, id, "工号已存在：" + no);
                Map<String, Object> v = new LinkedHashMap<>();
                v.put("staff_no", no);
                v.put("staff_name", name);
                v.put("team_id", teamId);
                v.put("phone", str(b, "phone"));
                v.put("status", statusOf(b));
                v.put("remark", str(b, "remark"));
                return persist("wms_staff", id, v, op, Map.of("staffNo", no));
            }
            default -> throw new BusinessException(BizCode.BIZ_FAIL, "未知主数据资源：" + res);
        }
    }

    // ==================== 六类主数据：删除（软删 + 引用校验） ====================

    public Map<String, Object> delete(String res, Map<String, Object> b) {
        Long id = lng(b, "id");
        if (id == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        }
        String table;
        switch (res) {
            case "supplier" -> {
                table = "wms_supplier";
                assertNotReferenced("SELECT COUNT(*) FROM wms_inbound_order WHERE supplier_id = ? AND deleted = 0",
                        id, "供应商已被入库单引用，不可删除，请改为停用");
            }
            case "customer" -> {
                table = "wms_customer";
                assertNotReferenced("SELECT COUNT(*) FROM wms_outbound_order WHERE customer_id = ? AND deleted = 0",
                        id, "客户已被出库单引用，不可删除，请改为停用");
            }
            case "carrier" -> table = "wms_carrier";
            case "pack-unit" -> table = "wms_pack_unit";
            case "team" -> {
                table = "wms_team";
                assertNotReferenced("SELECT COUNT(*) FROM wms_staff WHERE team_id = ? AND deleted = 0",
                        id, "班组下仍有作业人员，不可删除");
            }
            case "staff" -> table = "wms_staff";
            default -> throw new BusinessException(BizCode.BIZ_FAIL, "未知主数据资源：" + res);
        }
        int n = jdbcTemplate.update("UPDATE " + table + " SET deleted = 1, update_by = ?, update_time = NOW() "
                + "WHERE id = ? AND deleted = 0", operator(), id);
        if (n == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "记录不存在：" + id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        return out;
    }

    // ==================== 库位温区 ====================

    public Map<String, Object> locationPage(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE l.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        String keyword = str(body, "locationCode");
        if (StringUtils.hasText(keyword)) {
            where.append(" AND l.location_code LIKE ? ");
            args.add("%" + keyword.trim() + "%");
        }
        if (body.get("warehouseId") != null && StringUtils.hasText(String.valueOf(body.get("warehouseId")))) {
            where.append(" AND l.warehouse_id = ? ");
            args.add(Long.valueOf(String.valueOf(body.get("warehouseId"))));
        }
        String tz = str(body, "tempZone");
        if (StringUtils.hasText(tz)) {
            where.append(" AND l.temp_zone = ? ");
            args.add(tz);
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_location l " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> records = rows("""
                SELECT l.id, l.location_code, l.warehouse_id, w.warehouse_name, l.zone_id, l.location_type,
                       l.temp_zone, l.is_mixed, l.status
                FROM wms_location l LEFT JOIN wms_warehouse w ON w.id = l.warehouse_id
                """ + where + " ORDER BY l.id DESC LIMIT ?, ?", pageArgs.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    public Map<String, Object> locationSave(Map<String, Object> body) {
        Long id = lng(body, "id");
        String tz = req(body, "tempZone", "温区");
        if (!TEMP_ZONES.contains(tz)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "tempZone 仅支持 NORMAL/CHILL/FROZEN/HAZMAT");
        }
        if (id == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        }
        // wms_location 是 V1.0 存量表，update_by 是 bigint 用户 ID（新表才用 varchar 用户名）
        int n = jdbcTemplate.update("UPDATE wms_location SET temp_zone = ?, update_by = ?, update_time = NOW() "
                + "WHERE id = ? AND deleted = 0", tz, UserContext.getUserId(), id);
        if (n == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "库位不存在：" + id);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("tempZone", tz);
        return out;
    }

    /** 温区隔离校验：SKU 存储温区 vs 库位温区 vs 该库位已存库存的温区（禁止混放） */
    public Map<String, Object> tempCheck(Map<String, Object> body) {
        Long skuId = lng(body, "skuId");
        Long locationId = lng(body, "locationId");
        if (skuId == null || locationId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "skuId 与 locationId 必填");
        }
        List<Map<String, Object>> skus = rows("SELECT id, temp_zone FROM wms_sku WHERE id = ? AND deleted = 0", skuId);
        if (skus.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
        }
        List<Map<String, Object>> locs = rows(
                "SELECT id, location_code, temp_zone FROM wms_location WHERE id = ? AND deleted = 0", locationId);
        if (locs.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "库位不存在：" + locationId);
        }
        String skuTz = String.valueOf(skus.get(0).get("tempZone"));
        String locTz = String.valueOf(locs.get(0).get("tempZone"));
        List<Map<String, Object>> stored = rows("""
                SELECT DISTINCT COALESCE(s.temp_zone, 'NORMAL') AS temp_zone
                FROM wms_inventory.wms_inventory i JOIN wms_sku s ON s.id = i.sku_id
                WHERE i.deleted = 0 AND i.location_id = ? AND i.qty_on_hand > 0
                """, locationId);
        List<String> existing = new ArrayList<>();
        for (Map<String, Object> r : stored) {
            existing.add(String.valueOf(r.get("tempZone")));
        }
        boolean zoneOk = skuTz.equals(locTz);
        boolean mixOk = existing.stream().allMatch(z -> z.equals(skuTz));
        String message;
        if (!zoneOk) {
            message = "SKU 存储温区 " + skuTz + " 与库位温区 " + locTz + " 不一致，不可上架";
        } else if (!mixOk) {
            message = "该库位已存放其他温区(" + String.join("/", existing) + ")库存，禁止混放";
        } else {
            message = "温区兼容，可上架";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("compatible", zoneOk && mixOk);
        out.put("skuTempZone", skuTz);
        out.put("locationTempZone", locTz);
        out.put("existingTempZones", existing);
        out.put("message", message);
        return out;
    }

    // ==================== 内部工具 ====================

    private Map<String, Object> persist(String table, Long id, Map<String, Object> values, String op,
                                        Map<String, String> echo) {
        Long outId;
        if (id == null) {
            outId = IdWorker.getId();
            StringBuilder cols = new StringBuilder("id, ");
            StringBuilder marks = new StringBuilder("?, ");
            List<Object> args = new ArrayList<>();
            args.add(outId);
            for (Map.Entry<String, Object> e : values.entrySet()) {
                cols.append(e.getKey()).append(", ");
                marks.append("?, ");
                args.add(e.getValue());
            }
            cols.append("create_by, update_by");
            marks.append("?, ?");
            args.add(op);
            args.add(op);
            jdbcTemplate.update("INSERT INTO " + table + " (" + cols + ") VALUES (" + marks + ")", args.toArray());
        } else {
            outId = id;
            // V5.3 M2-6：字段级审计——更新前取旧行，逐字段对比写 wms_data_audit_log（只追加，同值不记）
            auditMasterUpdate(table, id, values, echo, op);
            StringBuilder set = new StringBuilder();
            List<Object> args = new ArrayList<>();
            for (Map.Entry<String, Object> e : values.entrySet()) {
                if (set.length() > 0) set.append(", ");
                set.append(e.getKey()).append(" = ?");
                args.add(e.getValue());
            }
            args.add(op);
            args.add(id);
            int n = jdbcTemplate.update("UPDATE " + table + " SET " + set + ", update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0", args.toArray());
            if (n == 0) {
                throw new BusinessException(BizCode.NOT_FOUND, "记录不存在：" + id);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(outId));
        out.putAll(echo);
        return out;
    }

    private void assertUnique(String table, String col, String value, Long excludeId, String msg) {
        Integer c = excludeId == null
                ? jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + col + " = ? AND deleted = 0",
                Integer.class, value)
                : jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE " + col + " = ? AND deleted = 0 AND id <> ?",
                Integer.class, value, excludeId);
        if (c != null && c > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg);
        }
    }

    private void assertNotReferenced(String countSql, Long id, String msg) {
        Integer c = jdbcTemplate.queryForObject(countSql, Integer.class, id);
        if (c != null && c > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, msg);
        }
    }

    private Integer statusOf(Map<String, Object> b) {
        if (b.get("status") == null || !StringUtils.hasText(String.valueOf(b.get("status")))) {
            return 1;
        }
        int s = Integer.parseInt(String.valueOf(b.get("status")));
        if (s != 0 && s != 1) {
            throw new BusinessException(BizCode.BIZ_FAIL, "status 仅支持 0/1");
        }
        return s;
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> raw = jdbcTemplate.queryForList(sql, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object val = e.getValue();
                if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                    val = String.valueOf(val);
                }
                row.put(key, val);
            }
            out.add(row);
        }
        return out;
    }

    private static String camel(String s) {
        if (s == null) return null;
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

    /**
     * V5.3 M2-6：主数据更新前逐字段 diff，写只追加的字段级审计日志。
     * 仅当旧值/新值不同才落行；biz_no 取调用方 echo 的第一个值（编码类字段）便于检索。
     */
    private void auditMasterUpdate(String table, Long id, Map<String, Object> values, Map<String, String> echo, String op) {
        try {
            List<Map<String, Object>> oldList = jdbcTemplate.queryForList("SELECT * FROM " + table + " WHERE id = ?", id);
            if (oldList.isEmpty()) return;
            Map<String, Object> oldRow = oldList.get(0);
            String bizNo = echo == null || echo.isEmpty() ? null : echo.values().iterator().next();
            for (Map.Entry<String, Object> e : values.entrySet()) {
                String col = e.getKey();
                String before = normAudit(oldRow.get(col));
                String after = normAudit(e.getValue());
                if (before.equals(after)) continue;
                jdbcTemplate.update("INSERT INTO wms_data_audit_log "
                                + "(id, biz_type, biz_id, biz_no, field_name, old_value, new_value, operator, operated_at) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, NOW())",
                        IdWorker.getId(), table, String.valueOf(id), bizNo, col,
                        truncAudit(before), truncAudit(after), op);
            }
        } catch (RuntimeException ignored) {
            // 审计写入失败不阻断主数据保存
        }
    }

    private static String normAudit(Object v) {
        if (v == null) return "";
        if (v instanceof BigDecimal b) return b.stripTrailingZeros().toPlainString();
        return String.valueOf(v).trim();
    }

    private static String truncAudit(String s) {
        if (s == null) return null;
        return s.length() <= 500 ? s : s.substring(0, 500);
    }

    private static String operator() {
        return UserContext.getUsername() == null ? "system" : UserContext.getUsername();
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String req(Map<String, Object> b, String key, String label) {
        String s = str(b, key);
        if (!StringUtils.hasText(s)) {
            throw new BusinessException(BizCode.BIZ_FAIL, label + "(" + key + ") 必填");
        }
        return s;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static BigDecimal dec(Map<String, Object> b, String key) {
        Object v = b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return new BigDecimal(String.valueOf(v).trim());
    }
}
