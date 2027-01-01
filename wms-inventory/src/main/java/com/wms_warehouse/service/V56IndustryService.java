package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.sql.Date;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.wms_warehouse.service.V56Support.*;

/**
 * V5.6 行业扩展（M14-5 2D 库位图 / M14-6 大屏只读状态 / M19-5 冷链 / M19-6 危化 /
 * M20-7 归档只读登记 / M13-14 自定义报表目录）。
 *
 * <p>只读库存展示显式加 {@code wms_inventory.wms_inventory} schema 前缀；本版不写库存、不删改真实流水表。
 */
@Service
public class V56IndustryService {

    @Autowired
    private V56Support s;

    // ==================== M14-5 2D 库位可视化 ====================

    @SuppressWarnings("unchecked")
    public Map<String, Object> locationMap(Map<String, Object> b) {
        Long warehouseId = lng(b, "warehouseId");
        if (warehouseId == null) warehouseId = 1001L;
        Set<Long> allowed = s.warehouseScopeGuard.allowedOrNull();
        if (allowed != null && !allowed.contains(warehouseId)) {
            throw new BusinessException(com.wms_warehouse.common.result.ResultCode.FORBIDDEN.getCode(),
                    "无权访问该仓库数据");
        }
        StringBuilder where = new StringBuilder(" WHERE l.warehouse_id = ? AND l.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        args.add(warehouseId);
        if (lng(b, "zoneId") != null) {
            where.append(" AND l.zone_id = ? ");
            args.add(lng(b, "zoneId"));
        }
        if (b.get("layerNo") != null && StringUtils.hasText(String.valueOf(b.get("layerNo")))) {
            where.append(" AND l.layer_no = ? ");
            args.add(Integer.parseInt(String.valueOf(b.get("layerNo"))));
        }
        List<Map<String, Object>> locs = s.rows("""
                SELECT l.id, l.location_code, l.warehouse_id, l.zone_id, l.row_no, l.col_no, l.layer_no,
                       l.location_type, l.temp_zone, l.max_capacity, l.status,
                       COALESCE((SELECT SUM(i.qty_on_hand) FROM wms_inventory.wms_inventory i
                                  WHERE i.location_id = l.id AND i.deleted = 0), 0) AS on_hand_qty
                FROM wms_location l
                """ + " " + where + "\n ORDER BY l.layer_no, l.row_no, l.col_no, l.id", args.toArray());
        Set<Object> layers = new LinkedHashSet<>();
        int occupied = 0;
        for (Map<String, Object> l : locs) {
            layers.add(l.get("layerNo") == null ? 0 : l.get("layerNo"));
            BigDecimal onHand = l.get("onHandQty") == null ? BigDecimal.ZERO
                    : new BigDecimal(String.valueOf(l.get("onHandQty")));
            l.put("occupied", onHand.signum() > 0);
            l.put("onHandQty", plain(onHand));
            if (onHand.signum() > 0) occupied++;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("warehouseId", String.valueOf(warehouseId));
        out.put("dimension", "2D");
        out.put("note", "基于 wms_location.row_no/col_no/layer_no；3D 后置，本版不渲染三维模型");
        out.put("total", locs.size());
        out.put("occupiedCount", occupied);
        out.put("layers", new ArrayList<>(layers));
        out.put("cells", locs);
        return out;
    }

    // ==================== M14-6 大屏只读轮播状态 ====================

    public Map<String, Object> screenStatus(Map<String, Object> b) {
        Set<Long> allowed = s.warehouseScopeGuard.allowedOrNull();
        StringBuilder dw = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> dargs = new ArrayList<>();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                dw.append(" AND 1 = 0 ");
            } else {
                dw.append(" AND warehouse_id IN (")
                        .append(allowed.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")))
                        .append(") ");
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("deviceCount", s.count("SELECT COUNT(*) FROM wms_device" + dw, dargs.toArray()));
        out.put("onlineDeviceCount", s.count("SELECT COUNT(*) FROM wms_device" + dw
                + " AND status = 'ONLINE'", dargs.toArray()));
        out.put("tempAlarmCount", s.count("""
                SELECT COUNT(*) FROM wms_temp_sample_log t
                WHERE t.alarm_flag = 1 AND t.operated_at >= DATE_SUB(NOW(), INTERVAL 24 HOUR)
                """));
        out.put("hazmatExpiringCount", s.count("""
                SELECT COUNT(*) FROM wms_hazmat_material
                WHERE qualification_expire IS NOT NULL
                  AND qualification_expire <= DATE_ADD(CURDATE(), INTERVAL 30 DAY)
                """));
        out.put("archiveCount", s.count("SELECT COUNT(*) FROM wms_archive_record WHERE deleted = 0"));
        out.put("dashboardEndpoints", List.of(
                "/wms_dashboard/inventory", "/wms_dashboard/progress", "/wms_dashboard/inbound",
                "/wms_dashboard/outbound", "/wms_dashboard/exception-alert"));
        return out;
    }

    // ==================== M19-5 冷链温控 ====================

    public Map<String, Object> tempThresholdUpsert(Map<String, Object> b) {
        Long warehouseId = lng(b, "warehouseId");
        String zone = str(b, "tempZone");
        BigDecimal min = dec(b, "minTemp");
        BigDecimal max = dec(b, "maxTemp");
        requireEnum(zone, TEMP_ZONES, "tempZone");
        if (warehouseId == null || min == null || max == null || min.compareTo(max) >= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/minTemp/maxTemp 必填且 minTemp < maxTemp");
        }
        s.requireWarehouseScope(warehouseId);
        final BigDecimal fMin = min, fMax = max;
        return s.idempotent(str(b, "requestId"), "V56_TEMP_THRESHOLD", () -> {
            s.jdbcTemplate.update("""
                    INSERT INTO wms_temp_threshold
                      (id, warehouse_id, temp_zone, min_temp, max_temp, enabled, remark,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, 1, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE min_temp = VALUES(min_temp), max_temp = VALUES(max_temp),
                      enabled = 1, remark = VALUES(remark), update_by = VALUES(update_by), update_time = NOW()
                    """, IdWorker.getId(), warehouseId, zone, fMin, fMax, str(b, "remark"),
                    operator(), operator());
            return Map.of("warehouseId", String.valueOf(warehouseId), "tempZone", zone,
                    "minTemp", fMin, "maxTemp", fMax);
        });
    }

    public Map<String, Object> tempSample(Map<String, Object> b) {
        Long deviceId = lng(b, "deviceId");
        Long locationId = lng(b, "locationId");
        String zone = str(b, "tempZone");
        BigDecimal temperature = dec(b, "temperature");
        requireEnum(zone, TEMP_ZONES, "tempZone");
        if (temperature == null) throw new BusinessException(BizCode.BIZ_FAIL, "temperature 必填");
        Map<String, Object> dev = s.requireDevice(deviceId, "TEMP_SENSOR", true);
        Long warehouseId = toLong(dev.get("warehouseId"));
        s.requireWarehouseScope(warehouseId);
        if (locationId != null) s.requireLocationInWarehouse(locationId, warehouseId, "温区库位");
        else locationId = toLong(dev.get("locationId"));
        Map<String, Object> loc = s.one("SELECT temp_zone FROM wms_location WHERE id = ? AND deleted = 0", locationId);
        if (loc == null) throw new BusinessException(BizCode.NOT_FOUND, "温区库位不存在：" + locationId);
        if (!zone.equals(str(loc, "tempZone"))) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "库位温区不匹配：要求 " + zone + "，库位实际 " + str(loc, "tempZone"));
        }
        Map<String, Object> th = s.one("""
                SELECT * FROM wms_temp_threshold
                WHERE warehouse_id = ? AND temp_zone = ? AND enabled = 1 AND deleted = 0
                """, warehouseId, zone);
        if (th == null) throw new BusinessException(BizCode.BIZ_FAIL, "未配置启用的温区阈值：" + zone);
        BigDecimal min = new BigDecimal(String.valueOf(th.get("minTemp")));
        BigDecimal max = new BigDecimal(String.valueOf(th.get("maxTemp")));
        final int alarm = (temperature.compareTo(min) < 0 || temperature.compareTo(max) > 0) ? 1 : 0;
        final Long fLoc = locationId;
        final String fCode = str(dev, "deviceCode");
        return s.idempotent(str(b, "requestId"), "V56_TEMP_SAMPLE", () -> {
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_temp_sample_log
                      (id, device_id, sensor_code, warehouse_id, location_id, temp_zone, temperature,
                       threshold_min, threshold_max, alarm_flag, sampled_at, simulated,
                       request_id, operator, operated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, COALESCE(?, NOW()), 1, ?, ?, NOW())
                    """, id, deviceId, fCode, warehouseId, fLoc, zone, temperature, min, max,
                    alarm, str(b, "sampledAt"), str(b, "requestId"), operator());
            s.recordUsage(deviceId, fCode, "TEMP", str(b, "requestId"), String.valueOf(fLoc), 5);
            return Map.of("id", String.valueOf(id), "deviceId", String.valueOf(deviceId),
                    "locationId", String.valueOf(fLoc), "tempZone", zone, "temperature", temperature,
                    "alarmFlag", alarm == 1, "thresholdMin", min, "thresholdMax", max);
        });
    }

    public Map<String, Object> tempSamplePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "temp_zone", str(b, "tempZone"), false);
        if (b.get("alarmFlag") != null && StringUtils.hasText(String.valueOf(b.get("alarmFlag")))) {
            where.append(" AND alarm_flag = ? ");
            args.add(Integer.parseInt(String.valueOf(b.get("alarmFlag"))));
        }
        return s.queryAppendPage("wms_temp_sample_log", where.toString(), args, "id DESC", b);
    }

    // ==================== M19-6 危险品 / 特殊物料 ====================

    public Map<String, Object> hazmatMaterialUpsert(Map<String, Object> b) {
        Long skuId = lng(b, "skuId");
        String hazClass = str(b, "hazmatClass");
        String storageZone = str(b, "storageZone");
        String qualificationNo = str(b, "qualificationNo");
        String expire = str(b, "qualificationExpire");
        requireEnum(hazClass, HAZMAT_CLASSES, "hazmatClass");
        if (skuId == null || !StringUtils.hasText(storageZone)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "skuId/storageZone 必填");
        }
        s.requireSku(skuId);
        final Date fExpire = StringUtils.hasText(expire) ? Date.valueOf(expire) : null;
        final int fAllowed = intOf(b, "isAllowed", 1);
        return s.idempotent(str(b, "requestId"), "V56_HAZMAT_MATERIAL", () -> {
            s.jdbcTemplate.update("""
                    INSERT INTO wms_hazmat_material
                      (id, sku_id, hazmat_class, qualification_no, qualification_expire, storage_zone,
                       is_allowed, remark, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE hazmat_class = VALUES(hazmat_class),
                      qualification_no = VALUES(qualification_no), qualification_expire = VALUES(qualification_expire),
                      storage_zone = VALUES(storage_zone), is_allowed = VALUES(is_allowed),
                      remark = VALUES(remark), update_by = VALUES(update_by), update_time = NOW(), deleted = 0
                    """, IdWorker.getId(), skuId, hazClass, qualificationNo, fExpire, storageZone,
                    fAllowed, str(b, "remark"), str(b, "requestId"), operator(), operator());
            return Map.of("skuId", String.valueOf(skuId), "hazmatClass", hazClass,
                    "storageZone", storageZone, "isAllowed", fAllowed == 1);
        });
    }

    public Map<String, Object> hazmatRuleUpsert(Map<String, Object> b) {
        String a = str(b, "classA");
        String c = str(b, "classB");
        String desc = str(b, "ruleDesc");
        requireEnum(a, HAZMAT_CLASSES, "classA");
        requireEnum(c, HAZMAT_CLASSES, "classB");
        if (!StringUtils.hasText(desc) || a.equals(c)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ruleDesc 必填且 classA/classB 不能相同");
        }
        final int fEnabled = intOf(b, "enabled", 1);
        return s.idempotent(str(b, "requestId"), "V56_HAZMAT_RULE", () -> {
            s.jdbcTemplate.update("""
                    INSERT INTO wms_hazmat_incompatibility
                      (id, class_a, class_b, rule_desc, enabled, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE rule_desc = VALUES(rule_desc), enabled = VALUES(enabled),
                      update_by = VALUES(update_by), update_time = NOW(), deleted = 0
                    """, IdWorker.getId(), a, c, desc, fEnabled, operator(), operator());
            return Map.of("classA", a, "classB", c, "ruleDesc", desc, "enabled", fEnabled == 1);
        });
    }

    @SuppressWarnings("unchecked")
    public Map<String, Object> hazmatCheck(Map<String, Object> b) {
        String storageZone = str(b, "storageZone");
        if (!StringUtils.hasText(storageZone)) throw new BusinessException(BizCode.BIZ_FAIL, "storageZone 必填");
        Object raw = b.get("skuIds");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "skuIds 必填且不能为空");
        }
        List<String> issues = new ArrayList<>();
        Map<String, String> classBySku = new LinkedHashMap<>();
        for (Object o : list) {
            Long skuId = toLong(o);
            if (skuId == null) continue;
            Map<String, Object> m = s.one("SELECT * FROM wms_hazmat_material WHERE sku_id = ? AND deleted = 0", skuId);
            if (m == null) {
                issues.add("SKU " + skuId + " 未登记危化资质");
                continue;
            }
            String skuKey = String.valueOf(skuId);
            String hazClass = str(m, "hazmatClass");
            classBySku.put(skuKey, hazClass);
            if (!StringUtils.hasText(str(m, "qualificationNo"))) issues.add("SKU " + skuId + " 缺少资质证号");
            Object exp = m.get("qualificationExpire");
            if (exp == null) issues.add("SKU " + skuId + " 缺少资质到期日");
            else if (exp instanceof Date d && d.before(Date.valueOf(java.time.LocalDate.now()))) {
                issues.add("SKU " + skuId + " 资质已过期");
            }
            if (m.get("isAllowed") != null && ((Number) m.get("isAllowed")).intValue() == 0) {
                issues.add("SKU " + skuId + " 标记为禁存");
            }
            if (!storageZone.equals(str(m, "storageZone"))) {
                issues.add("SKU " + skuId + " 指定分区 " + str(m, "storageZone") + " 与目标分区 " + storageZone + " 不符");
            }
        }
        List<Map<String, Object>> matrix = s.rows("""
                SELECT class_a, class_b, rule_desc, enabled FROM wms_hazmat_incompatibility
                WHERE deleted = 0 AND enabled = 1 ORDER BY id
                """);
        Set<String> present = new LinkedHashSet<>(classBySku.values());
        for (Map<String, Object> rule : matrix) {
            String a = str(rule, "classA"), c = str(rule, "classB");
            if (present.contains(a) && present.contains(c)) {
                issues.add("禁忌冲突：" + a + " 与 " + c + " — " + str(rule, "ruleDesc"));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("storageZone", storageZone);
        out.put("allowed", issues.isEmpty());
        out.put("issues", issues);
        out.put("matrix", matrix);
        return out;
    }

    public Map<String, Object> hazmatPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "hazmat_class", str(b, "hazmatClass"), false);
        s.appendText(where, args, "storage_zone", str(b, "storageZone"), false);
        return s.queryPage("wms_hazmat_material", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> hazmatRulePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "class_a", str(b, "classA"), false);
        return s.queryPage("wms_hazmat_incompatibility", where.toString(), args, "id DESC", b);
    }

    // ==================== M20-7 数据归档（只读登记 + 样本） ====================

    public Map<String, Object> archiveCreate(Map<String, Object> b) {
        Integer year = intOf(b, "archiveYear", 0);
        String sourceTable = str(b, "sourceTable");
        if (year < 2000 || year > 2100 || !"wms_inventory_txn".equals(sourceTable)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "archiveYear 合法且 sourceTable 仅支持 wms_inventory_txn（只读登记）");
        }
        final String fNo = "ARC-" + year + "-" + nextNo("TXN");
        final int fRows = Math.max(0, intOf(b, "rowCount", 0));
        return s.idempotent(str(b, "requestId"), "V56_ARCHIVE_CREATE", () -> {
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_archive_record
                      (id, archive_no, archive_year, source_table, row_count, min_txn_time, max_txn_time,
                       checksum, storage_ref, status, reconcile_summary, request_id,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'ARCHIVED', ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, fNo, year, sourceTable, fRows, str(b, "minTxnTime"), str(b, "maxTxnTime"),
                    str(b, "checksum"), str(b, "storageRef"),
                    str(b, "reconcileSummary") == null ? "归档后 qty_after - qty_before = qty_change 口径不变" : str(b, "reconcileSummary"),
                    str(b, "requestId"), operator(), operator());
            return Map.of("id", String.valueOf(id), "archiveNo", fNo, "archiveYear", year,
                    "sourceTable", sourceTable, "status", "ARCHIVED");
        });
    }

    public Map<String, Object> archiveSampleAdd(Map<String, Object> b) {
        String archiveNo = str(b, "archiveNo");
        if (!StringUtils.hasText(archiveNo)
                || s.count("SELECT COUNT(*) FROM wms_archive_record WHERE archive_no = ? AND deleted = 0", archiveNo) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "归档登记不存在：" + archiveNo);
        }
        Long sourceTxnId = lng(b, "sourceTxnId");
        String bizKey = str(b, "bizKey");
        BigDecimal before = dec(b, "qtyBefore");
        BigDecimal change = dec(b, "qtyChange");
        BigDecimal after = dec(b, "qtyAfter");
        String txnTime = str(b, "txnTime");
        if (sourceTxnId == null || !StringUtils.hasText(bizKey) || before == null || change == null
                || after == null || !StringUtils.hasText(txnTime)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "sourceTxnId/bizKey/qtyBefore/qtyChange/qtyAfter/txnTime 必填");
        }
        if (after.subtract(before).compareTo(change) != 0) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "归档样本对账口径不符：qty_after - qty_before 必须等于 qty_change");
        }
        return s.idempotent(str(b, "requestId"), "V56_ARCHIVE_SAMPLE", () -> {
            long id = IdWorker.getId();
            s.jdbcTemplate.update("""
                    INSERT INTO wms_archive_sample_txn
                      (id, archive_no, source_txn_id, biz_key, qty_before, qty_change, qty_after,
                       txn_time, ref_order_no, operator, operated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                    """, id, archiveNo, sourceTxnId, bizKey, before, change, after,
                    txnTime, str(b, "refOrderNo"), operator());
            return Map.of("id", String.valueOf(id), "archiveNo", archiveNo,
                    "sourceTxnId", String.valueOf(sourceTxnId), "reconcileOk", true);
        });
    }

    public Map<String, Object> archivePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "archive_no", str(b, "archiveNo"), true);
        if (b.get("archiveYear") != null && StringUtils.hasText(String.valueOf(b.get("archiveYear")))) {
            where.append(" AND archive_year = ? ");
            args.add(Integer.parseInt(String.valueOf(b.get("archiveYear"))));
        }
        return s.queryPage("wms_archive_record", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> archiveSamplePage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "archive_no", str(b, "archiveNo"), true);
        return s.queryAppendPage("wms_archive_sample_txn", where.toString(), args, "id DESC", b);
    }

    // ==================== M13-14 自定义报表目录（外接 BI + 模板） ====================

    public Map<String, Object> reportUpsert(Map<String, Object> b) {
        String code = str(b, "reportCode");
        String name = str(b, "reportName");
        String category = str(b, "category");
        String dataSource = str(b, "dataSource");
        String template = str(b, "exportTemplate");
        String status = str(b, "status");
        requireEnum(category, REPORT_CATEGORIES, "category");
        if (status == null) status = "ACTIVE";
        if (!List.of("ACTIVE", "DISABLED").contains(status)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "status 必须为 ACTIVE/DISABLED");
        }
        if (!StringUtils.hasText(code) || !StringUtils.hasText(name)
                || !StringUtils.hasText(dataSource) || !StringUtils.hasText(template)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "reportCode/reportName/dataSource/exportTemplate 必填");
        }
        final String fStatus = status;
        return s.idempotent(str(b, "requestId"), "V56_REPORT_UPSERT", () -> {
            s.jdbcTemplate.update("""
                    INSERT INTO wms_report_definition
                      (id, report_code, report_name, category, data_source, bi_url, export_template,
                       params_json, status, remark, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE report_name = VALUES(report_name), category = VALUES(category),
                      data_source = VALUES(data_source), bi_url = VALUES(bi_url),
                      export_template = VALUES(export_template), params_json = VALUES(params_json),
                      status = VALUES(status), remark = VALUES(remark),
                      update_by = VALUES(update_by), update_time = NOW(), deleted = 0
                    """, IdWorker.getId(), code, name, category, dataSource, str(b, "biUrl"), template,
                    str(b, "paramsJson"), fStatus, str(b, "remark"), str(b, "requestId"), operator(), operator());
            return Map.of("reportCode", code, "reportName", name, "status", fStatus);
        });
    }

    public Map<String, Object> reportExport(Map<String, Object> b) {
        String code = str(b, "reportCode");
        String format = str(b, "exportFormat");
        if (format == null) format = "CSV";
        requireEnum(format, EXPORT_FORMATS, "exportFormat");
        Map<String, Object> def = s.one("""
                SELECT * FROM wms_report_definition
                WHERE report_code = ? AND status = 'ACTIVE' AND deleted = 0
                """, code);
        if (def == null) throw new BusinessException(BizCode.NOT_FOUND, "报表定义不存在或已停用：" + code);
        final String fFormat = format;
        final String fTemplate = str(def, "exportTemplate");
        final int fRows = Math.max(0, intOf(b, "rowCount", 0));
        return s.idempotent(str(b, "requestId"), "V56_REPORT_EXPORT", () -> {
            String fileName = code + "-" + java.time.LocalDate.now() + "." + fFormat.toLowerCase();
            String header = templateHeader(str(def, "category"));
            s.jdbcTemplate.update("""
                    INSERT INTO wms_report_export_log
                      (id, report_code, export_format, file_name, row_count, template_code, exported_by, exported_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, NOW())
                    """, IdWorker.getId(), code, fFormat, fileName, fRows, fTemplate, operator());
            return Map.of("reportCode", code, "exportFormat", fFormat, "fileName", fileName,
                    "templateCode", fTemplate, "header", header, "rowCount", fRows,
                    "note", "仅生成导出模板与导出记录；外接 BI 报表不在此自研取数");
        });
    }

    private static String templateHeader(String category) {
        return switch (category == null ? "CUSTOM" : category) {
            case "INVENTORY" -> "仓库编码,库位编码,SKU编码,批次,在库数量,可用数量,库龄天数";
            case "OUTBOUND" -> "出库单号,订单日期,货主,SKU编码,出库数量,月台编码";
            case "INBOUND" -> "入库单号,到货日期,货主,SKU编码,入库数量,库位编码";
            case "FINANCE" -> "账单号,货主,账期起,账期止,应收金额,状态";
            default -> "报表编码,统计维度,统计口径,数值,生成时间";
        };
    }

    public Map<String, Object> reportPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder();
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "report_code", str(b, "reportCode"), true);
        s.appendText(where, args, "category", str(b, "category"), false);
        s.appendText(where, args, "status", str(b, "status"), false);
        return s.queryPage("wms_report_definition", where.toString(), args, "id DESC", b);
    }

    public Map<String, Object> reportExportPage(Map<String, Object> b) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        s.appendText(where, args, "report_code", str(b, "reportCode"), true);
        return s.queryAppendPage("wms_report_export_log", where.toString(), args, "id DESC", b);
    }
}
