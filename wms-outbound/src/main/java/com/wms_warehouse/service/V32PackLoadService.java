package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.dto.biz.ShipRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.2 F-03/F-04：复核后打包称重贴标、集货装车与逐单发运。
 *
 * <p>复核复用 V3.1 wms_pda_check_record；面单/装箱单复用 V3.1 wms_label_template；
 * 发运复用 WmsOutboundBizService.ship（不复制发货与库存扣减逻辑）。
 */
@Service
public class V32PackLoadService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WmsOutboundBizService outboundBizService;

    public Map<String, Object> packagePage(Integer pageNum, Integer pageSize, Long orderId, String status) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (orderId != null) { where.append(" AND order_id=? "); args.add(orderId); }
        if (status != null && !status.isBlank()) { where.append(" AND status=? "); args.add(status.trim()); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_package" + where, Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        return pageOut(jdbcTemplate.queryForList(
                "SELECT * FROM wms_package" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray()), total);
    }

    public Map<String, Object> packageCreate(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        List<Map<String, Object>> replay = jdbcTemplate.queryForList(
                "SELECT * FROM wms_package WHERE request_id=? AND deleted=0 LIMIT 1", requestId);
        if (!replay.isEmpty()) {
            Map<String, Object> out = stringifyIds(replay.get(0));
            out.put("replayed", true);
            return out;
        }
        Long orderId = num(body.get("orderId"));
        if (orderId == null) throw new BusinessException(BizCode.FIELD_READONLY, "orderId 不能为空");
        requirePassedCheck(orderId);
        List<?> items = body.get("items") instanceof List<?> l ? l : List.of();
        if (items.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "箱内明细不能为空");
        BigDecimal theory = BigDecimal.ZERO;
        for (Object element : items) {
            Map<?, ?> m = (Map<?, ?>) element;
            Long skuId = num(m.get("skuId"));
            BigDecimal qty = new BigDecimal(String.valueOf(m.get("qty")));
            if (qty.compareTo(BigDecimal.ZERO) <= 0) throw new BusinessException(BizCode.FIELD_READONLY, "箱内数量必须大于 0");
            List<BigDecimal> weights = jdbcTemplate.queryForList(
                    "SELECT weight FROM wms_sku WHERE id=? AND deleted=0", BigDecimal.class, skuId);
            // SKU.weight 为空时按 1.000 kg/件兜底，避免理论重量为 null 使称重校验失效
            BigDecimal unitWeight = weights.isEmpty() || weights.get(0) == null ? BigDecimal.ONE : weights.get(0);
            theory = theory.add(unitWeight.multiply(qty));
        }
        List<Map<String, Object>> order = jdbcTemplate.queryForList(
                "SELECT order_no, warehouse_id, owner_id FROM wms_outbound_order WHERE id=? AND deleted=0", orderId);
        if (order.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderId);
        Long id = IdWorker.getId();
        String no = "PK-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%06d", Math.abs(id % 1000000));
        BigDecimal tolerance = body.get("weightTolerancePct") == null ? new BigDecimal("5.00")
                : new BigDecimal(String.valueOf(body.get("weightTolerancePct")));
        jdbcTemplate.update(
                "INSERT INTO wms_package (id, package_no, order_id, order_no, warehouse_id, owner_id, item_json, theory_weight, "
                        + "weight_tolerance_pct, status, request_id, operator, create_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'CREATED', ?, ?, ?)",
                id, no, orderId, str(order.get(0).get("order_no")), num(order.get(0).get("warehouse_id")),
                num(order.get(0).get("owner_id")),
                items.toString(), theory.setScale(3, RoundingMode.HALF_UP), tolerance,
                requestId, operator(), operator());
        return Map.of("id", String.valueOf(id), "packageNo", no,
                "theoryWeight", theory.setScale(3, RoundingMode.HALF_UP).toPlainString(), "status", "CREATED");
    }

    /** 称重超差：先落 WEIGHT_MISMATCH 状态，再以 40001 + 偏差率拦截，禁止装车。 */
    public Map<String, Object> packageWeight(Long id, Map<String, Object> body) {
        Map<String, Object> row = requirePackage(id);
        BigDecimal theory = new BigDecimal(String.valueOf(row.get("theory_weight")));
        BigDecimal actual = new BigDecimal(String.valueOf(body.get("actualWeight")));
        BigDecimal tolerance = new BigDecimal(String.valueOf(row.get("weight_tolerance_pct")));
        BigDecimal deviation = theory.compareTo(BigDecimal.ZERO) == 0 ? BigDecimal.ZERO
                : actual.subtract(theory).abs().divide(theory, 4, RoundingMode.HALF_UP).multiply(BigDecimal.valueOf(100));
        boolean ok = deviation.compareTo(tolerance) <= 0;
        jdbcTemplate.update(
                "UPDATE wms_package SET actual_weight=?, status=?, operator=COALESCE(?, operator), update_by=? "
                        + "WHERE id=? AND deleted=0 AND status IN ('CREATED','WEIGHT_OK','WEIGHT_MISMATCH')",
                actual, ok ? "WEIGHT_OK" : "WEIGHT_MISMATCH", operator(), operator(), id);
        if (!ok) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "实测重量偏差率 " + deviation.setScale(2, RoundingMode.HALF_UP)
                            + "% 超过阈值 " + tolerance.stripTrailingZeros().toPlainString() + "%，需复核");
        }
        return Map.of("id", String.valueOf(id), "status", "WEIGHT_OK", "theoryWeight", theory.toPlainString(),
                "actualWeight", actual.toPlainString(), "deviationPct", deviation.setScale(2, RoundingMode.HALF_UP).toPlainString());
    }

    /** 贴标：渲染面单/装箱单 HTML，并将包裹置 PACKED。 */
    public Map<String, Object> packageLabel(Long id, Map<String, Object> body) {
        Map<String, Object> row = requirePackage(id);
        if (!"WEIGHT_OK".equals(str(row.get("status"))) && !"PACKED".equals(str(row.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "包裹称重未通过，禁止贴标");
        }
        String templateCode = str(body.get("templateCode"));
        if (templateCode == null || templateCode.isBlank()) templateCode = "TPL-PACKAGE";
        List<Map<String, Object>> tpls = jdbcTemplate.queryForList(
                "SELECT * FROM wms_label_template WHERE template_code=? AND deleted=0 AND status=1", templateCode);
        if (tpls.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "标签模板不存在：" + templateCode);
        Map<String, Object> tpl = tpls.get(0);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.putAll(row);
        if (body.get("fields") instanceof Map<?, ?> extra) {
            extra.forEach((k, v) -> fields.put(String.valueOf(k), v));
        }
        String html = str(tpl.get("content"));
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            html = html.replace("${" + e.getKey() + "}", e.getValue() == null ? "" : String.valueOf(e.getValue()));
        }
        jdbcTemplate.update("UPDATE wms_package SET status='PACKED', update_by=? WHERE id=? AND deleted=0", operator(), id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("templateCode", templateCode);
        out.put("widthMm", tpl.get("width_mm"));
        out.put("heightMm", tpl.get("height_mm"));
        out.put("html", html);
        out.put("status", "PACKED");
        return out;
    }

    public Map<String, Object> loadPage(Integer pageNum, Integer pageSize, String status) {
        int pn = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int ps = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 200);
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (status != null && !status.isBlank()) { where.append(" AND status=? "); args.add(status.trim()); }
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_load_order" + where, Integer.class, args.toArray());
        args.add(ps);
        args.add((pn - 1) * ps);
        return pageOut(jdbcTemplate.queryForList(
                "SELECT * FROM wms_load_order" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", args.toArray()), total);
    }

    public Map<String, Object> loadItems(Long loadId) {
        return pageOut(jdbcTemplate.queryForList(
                "SELECT * FROM wms_load_order_item WHERE load_id=? AND deleted=0 ORDER BY id", loadId), null);
    }

    public Map<String, Object> loadCreate(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        List<Map<String, Object>> replay = jdbcTemplate.queryForList(
                "SELECT * FROM wms_load_order WHERE request_id=? AND deleted=0 LIMIT 1", requestId);
        if (!replay.isEmpty()) {
            Map<String, Object> out = stringifyIds(replay.get(0));
            out.put("replayed", true);
            return out;
        }
        Long id = IdWorker.getId();
        String no = "LD-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"))
                + "-" + String.format("%06d", Math.abs(id % 1000000));
        jdbcTemplate.update(
                "INSERT INTO wms_load_order (id, load_no, warehouse_id, carrier, vehicle_no, driver, status, request_id, create_by) "
                        + "VALUES (?, ?, ?, ?, ?, ?, 'LOADING', ?, ?)",
                id, no, num(body.get("warehouseId")) == null ? 1001L : num(body.get("warehouseId")),
                str(body.get("carrier")), str(body.get("vehicleNo")), str(body.get("driver")), requestId, operator());
        return Map.of("id", String.valueOf(id), "loadNo", no, "status", "LOADING");
    }

    public Map<String, Object> loadAddItems(Long loadId, Map<String, Object> body) {
        Map<String, Object> load = requireLoad(loadId);
        if (!"LOADING".equals(str(load.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仅装车中单据可添加集货明细");
        }
        List<?> items = body.get("items") instanceof List<?> l ? l : List.of();
        if (items.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "集货明细不能为空");
        int added = 0;
        for (Object element : items) {
            Map<?, ?> m = (Map<?, ?>) element;
            Long orderId = num(m.get("orderId"));
            if (orderId == null) throw new BusinessException(BizCode.FIELD_READONLY, "集货明细缺少 orderId");
            requirePassedCheck(orderId);
            requirePackagesReady(orderId);
            List<Map<String, Object>> order = jdbcTemplate.queryForList(
                    "SELECT order_no FROM wms_outbound_order WHERE id=? AND deleted=0", orderId);
            if (order.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderId);
            Long packageId = num(m.get("packageId"));
            if (packageId != null) {
                Integer ok = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM wms_package WHERE id=? AND order_id=? AND deleted=0 "
                                + "AND status IN ('PACKED','LOADED')", Integer.class, packageId, orderId);
                if (ok == null || ok == 0) throw new BusinessException(BizCode.FIELD_READONLY, "包裹未打包称重通过：" + packageId);
            }
            added += jdbcTemplate.update(
                    "INSERT IGNORE INTO wms_load_order_item (id, load_id, order_id, order_no, package_id, staging_location, loaded_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, NOW())",
                    IdWorker.getId(), loadId, orderId, str(order.get(0).get("order_no")), packageId,
                    str(m.get("stagingLocation")));
            if (packageId != null) {
                jdbcTemplate.update("UPDATE wms_package SET status='LOADED' WHERE id=? AND deleted=0", packageId);
            }
        }
        return Map.of("id", String.valueOf(loadId), "added", added);
    }

    public Map<String, Object> loadSeal(Long loadId, Map<String, Object> body) {
        String sealNo = requireStr(body, "sealNo");
        int n = jdbcTemplate.update(
                "UPDATE wms_load_order SET status='SEALED', seal_no=?, update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='LOADING'", sealNo, operator(), loadId);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅装车中单据可封签");
        return Map.of("id", String.valueOf(loadId), "status", "SEALED", "sealNo", sealNo);
    }

    /** 封签后发运：逐单复用既有 ship 业务实现，幂等键 loadId:orderId 不重复发运。 */
    public Map<String, Object> loadShip(Long loadId, Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Map<String, Object> load = requireLoad(loadId);
        if ("SHIPPED".equals(str(load.get("status")))) {
            return Map.of("id", String.valueOf(loadId), "status", "SHIPPED", "shippedOrders", List.of(), "replayed", true);
        }
        if (!"SEALED".equals(str(load.get("status")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "装车单未封签，禁止发运");
        }
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT * FROM wms_load_order_item WHERE load_id=? AND deleted=0 ORDER BY id", loadId);
        if (items.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "装车单没有集货明细");
        List<String> shipped = new ArrayList<>();
        for (Map<String, Object> item : items) {
            Long orderId = ((Number) item.get("order_id")).longValue();
            requirePassedCheck(orderId);
            requirePackagesReady(orderId);
            ShipRequest req = new ShipRequest();
            req.setRequestId(requestId + ":" + orderId);
            req.setCarrier(str(body.get("carrier")) == null ? str(load.get("carrier")) : str(body.get("carrier")));
            req.setTrackingNo(str(load.get("seal_no")) + "-" + orderId);
            outboundBizService.ship(orderId, req);
            shipped.add(String.valueOf(orderId));
        }
        int n = jdbcTemplate.update(
                "UPDATE wms_load_order SET status='SHIPPED', shipped_at=NOW(), update_by=? "
                        + "WHERE id=? AND deleted=0 AND status='SEALED'", operator(), loadId);
        if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "装车单状态已变化，请刷新后重试");
        return Map.of("id", String.valueOf(loadId), "status", "SHIPPED", "shippedOrders", shipped);
    }

    private void requirePassedCheck(Long orderId) {
        Integer ok = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_pda_check_record WHERE order_id=? AND status='PASSED' AND deleted=0",
                Integer.class, orderId);
        if (ok == null || ok == 0) throw new BusinessException(BizCode.FIELD_READONLY, "未完成复核");
    }

    private void requirePackagesReady(Long orderId) {
        Integer bad = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_package WHERE order_id=? AND deleted=0 "
                        + "AND status IN ('CREATED','WEIGHT_MISMATCH')", Integer.class, orderId);
        if (bad != null && bad > 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "存在未通过称重的包裹");
        }
    }

    private Map<String, Object> requirePackage(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_package WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "包裹不存在：" + id);
        return rows.get(0);
    }

    private Map<String, Object> requireLoad(Long id) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_load_order WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, "装车单不存在：" + id);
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

    private static Map<String, Object> pageOut(List<Map<String, Object>> rows, Integer total) {
        List<Map<String, Object>> records = new ArrayList<>();
        for (Map<String, Object> r : rows) records.add(stringifyIds(r));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", total == null ? records.size() : total);
        return out;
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
