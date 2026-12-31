package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.dto.biz.GenerateWaveRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * V5.3 M11-1：波次模板（合并条件 = 仓库 + 承运商 + 波次类型 + 最大单数）与按模板生成波次。
 * 模板只决定「选哪些已分配出库单」；真正建波次与拣货任务仍走 V1.2 {@link WmsWaveBizService#generate}。
 */
@Service
public class V53WaveService {

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private WmsWaveBizService waveBizService;

    public Map<String, Object> templateSave(Map<String, Object> body) {
        Long id = toLong(body.get("id"));
        String code = str(body, "templateCode");
        String name = str(body, "templateName");
        Long wh = toLong(body.get("warehouseId"));
        if (!StringUtils.hasText(code) || !StringUtils.hasText(name) || wh == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "templateCode/templateName/warehouseId 必填");
        }
        warehouseScopeGuard.assertWriteWarehouse(wh);
        if (count("SELECT COUNT(*) FROM wms_warehouse WHERE id = ? AND deleted = 0", wh) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "仓库不存在：" + wh);
        }
        String carrier = str(body, "carrier");
        String waveType = StringUtils.hasText(str(body, "waveType")) ? str(body, "waveType") : "按订单";
        String releaseMode = StringUtils.hasText(str(body, "releaseMode")) ? str(body, "releaseMode") : "MANUAL";
        if (!"MANUAL".equals(releaseMode) && !"AUTO".equals(releaseMode)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "releaseMode 仅支持 MANUAL/AUTO");
        }
        int maxOrders = body.get("maxOrders") == null || !StringUtils.hasText(String.valueOf(body.get("maxOrders")))
                ? 50 : Integer.parseInt(String.valueOf(body.get("maxOrders")).trim());
        if (maxOrders <= 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "maxOrders 必须大于 0");
        }
        int enabled = body.get("enabled") == null ? 1 : (boolOf(body.get("enabled")) ? 1 : 0);
        if (id == null) {
            if (count("SELECT COUNT(*) FROM wms_wave_template WHERE template_code = ? AND deleted = 0", code) > 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "模板编码已存在：" + code);
            }
            long newId = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_wave_template
                        (id, template_code, template_name, warehouse_id, carrier, wave_type, release_mode, max_orders,
                         enabled, remark, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, newId, code, name, wh, carrier, waveType, releaseMode, maxOrders, enabled,
                    str(body, "remark"), operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(newId));
            r.put("templateCode", code);
            return r;
        }
        if (count("SELECT COUNT(*) FROM wms_wave_template WHERE template_code = ? AND id <> ? AND deleted = 0", code, id) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "模板编码已存在：" + code);
        }
        int n = jdbcTemplate.update("UPDATE wms_wave_template SET template_code = ?, template_name = ?, warehouse_id = ?, carrier = ?, "
                        + "wave_type = ?, release_mode = ?, max_orders = ?, enabled = ?, remark = ?, update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND deleted = 0",
                code, name, wh, carrier, waveType, releaseMode, maxOrders, enabled, str(body, "remark"), operator(), id);
        if (n == 0) throw new BusinessException(BizCode.NOT_FOUND, "模板不存在：" + id);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", String.valueOf(id));
        r.put("templateCode", code);
        return r;
    }

    public Map<String, Object> templatePage(Map<String, Object> body) {
        int pageNum = intOf(body.get("pageNum"), 1);
        int pageSize = intOf(body.get("pageSize"), 10);
        List<Object> args = new ArrayList<>();
        StringBuilder where = new StringBuilder(" WHERE t.deleted = 0 ");
        Long wh = toLong(body.get("warehouseId"));
        if (wh != null) {
            warehouseScopeGuard.assertQueryWarehouse(wh);
            where.append(" AND t.warehouse_id = ? ");
            args.add(wh);
        } else {
            Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
            if (allowed != null) {
                if (allowed.isEmpty()) where.append(" AND 1 = 0 ");
                else where.append(" AND t.warehouse_id IN (").append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
            }
        }
        if (body.get("enabled") != null && StringUtils.hasText(String.valueOf(body.get("enabled")))) {
            where.append(" AND t.enabled = ? ");
            args.add(boolOf(body.get("enabled")) ? 1 : 0);
        }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_wave_template t" + where, Integer.class, args.toArray());
        args.add(pageSize);
        args.add((pageNum - 1) * pageSize);
        List<Map<String, Object>> raw = jdbcTemplate.queryForList("SELECT t.*, "
                + "(SELECT warehouse_name FROM wms_warehouse w WHERE w.id = t.warehouse_id) warehouse_name "
                + "FROM wms_wave_template t" + where + " ORDER BY t.id LIMIT ? OFFSET ?", args.toArray());
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object v = e.getValue();
                if (v != null && ("id".equals(key) || key.endsWith("Id"))) v = String.valueOf(v);
                row.put(key, v);
            }
            records.add(row);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total == null ? 0 : total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    public Map<String, Object> templateDelete(Map<String, Object> body) {
        Long id = toLong(body.get("id"));
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        List<Map<String, Object>> list = jdbcTemplate.queryForList(
                "SELECT id, warehouse_id FROM wms_wave_template WHERE id = ? AND deleted = 0", id);
        if (list.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "模板不存在：" + id);
        warehouseScopeGuard.assertWriteWarehouse(toLong(list.get(0).get("warehouse_id")));
        jdbcTemplate.update("UPDATE wms_wave_template SET deleted = 1, update_by = ?, update_time = NOW() WHERE id = ?", operator(), id);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", String.valueOf(id));
        return r;
    }

    public Map<String, Object> generateByTemplate(Map<String, Object> body) {
        String code = str(body, "templateCode");
        if (!StringUtils.hasText(code)) throw new BusinessException(BizCode.BIZ_FAIL, "templateCode 必填");
        List<Map<String, Object>> list = jdbcTemplate.queryForList(
                "SELECT * FROM wms_wave_template WHERE template_code = ? AND deleted = 0", code);
        if (list.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "波次模板不存在：" + code);
        Map<String, Object> t = list.get(0);
        if (!boolOf(t.get("enabled")) && !"1".equals(String.valueOf(t.get("enabled")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "波次模板已停用：" + code);
        }
        Long wh = toLong(t.get("warehouse_id"));
        warehouseScopeGuard.assertWriteWarehouse(wh);
        GenerateWaveRequest req = new GenerateWaveRequest();
        req.setWarehouseId(wh);
        req.setCarrier(str(t, "carrier"));
        req.setWaveType(str(t, "wave_type"));
        req.setMaxOrders(toLong(t.get("max_orders")) == null ? null : toLong(t.get("max_orders")).intValue());
        String requestId = str(body, "requestId");
        req.setRequestId(StringUtils.hasText(requestId) ? requestId : "v53-wave-" + IdWorker.getIdStr());
        Map<String, Object> result = waveBizService.generate(req);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateCode", code);
        out.put("maxOrders", req.getMaxOrders());
        out.put("waveType", req.getWaveType());
        out.putAll(result);
        return out;
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    private static int intOf(Object v, int dft) {
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return dft;
        return Integer.parseInt(String.valueOf(v).trim());
    }

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String camel(String s) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') up = true;
            else if (up) { sb.append(Character.toUpperCase(c)); up = false; }
            else sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static boolean boolOf(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }
}
