package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.ResultCode;
import com.wms_warehouse.entity.WmsInventory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V5.5 对外集成与通知通道底座：三层幂等、V3.3 映射/回传任务复用、元信息与范围守卫。
 *
 * <p><b>数据源与事务</b>：本服务**不加 @DS、不加 @Transactional**（默认主库 wms_warehouse；
 * 库存写入经 {@link InventoryCoreService} 的 @DS("inv") 独立事务，见速查 #27）。
 * 读库存显式 {@code wms_inventory.wms_inventory} schema。
 *
 * <p><b>三层幂等</b>：requestId（wms_request_log）→ (app_code, ext_order_no, doc_type)
 * （复用 V3.3 wms_open_order_map 唯一键）→ payload_hash（SHA-256 标准化载荷）；同单不同内容拒 40001。
 */
@Service
public class V55CoreService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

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

    // ==================== 元信息 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("docTypes", List.of(
                "ERP_PURCHASE_IN", "ERP_MASTER", "OMS_ORDER", "TMS_SHIPMENT", "SRM_APPOINT",
                "SRM_ASN", "ECOM_ORDER", "STORE_REPLENISH", "STORE_TRANSFER",
                "SOAP_LEGACY_IN", "RETURN_OUT_SUP", "RETURN_OUT_CUST"));
        enums.put("docStatuses", List.of("RECEIVED", "ACCEPTED", "DONE", "REJECTED", "CANCELLED"));
        enums.put("callbackEvents", List.of("ACCEPTED", "ALLOCATED", "PICKED", "SHIPPED", "CANCELLED"));
        enums.put("callbackStatuses", List.of("PENDING", "SUCCESS", "FAILED"));
        enums.put("channels", List.of("IN_SITE", "EMAIL", "SMS"));
        enums.put("notifyStatuses", List.of("SENT", "DELIVERED", "FAILED"));
        enums.put("traceStatuses", List.of("CREATED", "PICKED_UP", "IN_TRANSIT", "DELIVERED", "EXCEPTION"));
        enums.put("masterTypes", List.of("SKU", "SUPPLIER", "CUSTOMER", "CARRIER"));
        enums.put("returnTypes", List.of("SUPPLIER", "CUSTOMER"));
        enums.put("returnStatuses", List.of("CREATED", "APPROVED", "DONE", "CANCELLED"));
        out.put("enums", enums);
        out.put("partners", rows("SELECT * FROM wms_v55_partner WHERE status = 1 AND deleted = 0 ORDER BY id"));
        out.put("templates", rows("SELECT * FROM wms_v55_message_template WHERE status = 1 AND deleted = 0 ORDER BY id"));

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        out.put("warehouses", warehouses);
        out.put("skus", rows("SELECT id, sku_code, sku_name, weight FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("locations", rows("SELECT id, location_code, warehouse_id FROM wms_location WHERE deleted = 0 ORDER BY id"));
        out.put("suppliers", rows("SELECT id, supplier_code, supplier_name FROM wms_supplier WHERE status = 1 AND deleted = 0 ORDER BY id"));
        out.put("customers", rows("SELECT id, customer_code, customer_name FROM wms_customer WHERE status = 1 AND deleted = 0 ORDER BY id"));
        out.put("carriers", rows("SELECT id, carrier_code, carrier_name FROM wms_carrier WHERE status = 1 AND deleted = 0 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        return out;
    }

    // ==================== 三层幂等受理 ====================

    /** 检查对接方启用且支持该 doc_type（fail-closed，未知 appCode/docType 直接拒绝） */
    public Map<String, Object> requirePartner(String appCode, String docType) {
        Map<String, Object> partner = one("SELECT * FROM wms_v55_partner WHERE app_code = ? AND status = 1 AND deleted = 0", appCode);
        if (partner == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "对接方不存在或已停用：" + appCode);
        }
        String types = String.valueOf(partner.get("doc_types"));
        boolean allowed = Arrays.stream(types.split(","))
                .map(String::trim).anyMatch(t -> t.equals(docType));
        if (!allowed) {
            throw new BusinessException(BizCode.BIZ_FAIL, "对接方 " + appCode + " 不支持单据类型：" + docType);
        }
        return partner;
    }

    /** 适配层动作：集成单已先落库，可安全写入带 doc_id 外键的依赖表 */
    @FunctionalInterface
    public interface DocAction {
        Map<String, Object> apply(long docId, String docNo);
    }

    /**
     * 统一受理入口：三层幂等 + 建档 + 写 V3.3 映射。
     * 集成单先落库，再执行适配器动作（保证 SOAP 日志 / 退货出库单等外键自洽）。
     *
     * @param action 业务侧动作，返回 status/partnerCode/waybillNo/extStatus 等结果字段
     */
    public Map<String, Object> acceptDoc(String appCode, String docType, String docPrefix,
                                         String extOrderNo, String requestId,
                                         Map<String, Object> payload, DocAction action) {
        String reqId = requireRequestId(requestId);
        if (!StringUtils.hasText(extOrderNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "extOrderNo 必填");
        }
        requirePartner(appCode, docType);
        String hash = payloadHash(payload);
        String payloadJson = jsonOf(payload);

        Map<String, Object> replay = idempotentService.beginOrReplay(reqId, "V55_" + docType, extOrderNo);
        if (replay != null) {
            Map<String, Object> r = new LinkedHashMap<>(replay);
            r.put("replayed", true);
            return r;
        }
        try {
            Map<String, Object> existing = one("SELECT * FROM wms_open_order_map "
                    + "WHERE app_code = ? AND ext_order_no = ? AND doc_type = ? AND deleted = 0",
                    appCode, extOrderNo, docType);
            if (existing != null) {
                if (!hash.equals(str(existing, "payload_hash"))) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "外部单号已存在且内容不一致：" + appCode + "/" + extOrderNo + "/" + docType + "，如需改单请先取消再重推");
                }
                Map<String, Object> r = docDetail(String.valueOf(existing.get("wms_doc_no")));
                r.put("replayed", true);
                idempotentService.finish(reqId, r);
                return r;
            }

            long docId = IdWorker.getId();
            String docNo = nextNo(docPrefix);
            jdbcTemplate.update("""
                    INSERT INTO wms_v55_integration_doc
                      (id, doc_no, app_code, doc_type, ext_order_no, payload_hash, request_id, status,
                       warehouse_id, owner_id, sku_id, location_id, batch_no, qty,
                       partner_code, wms_doc_id, wms_doc_no, waybill_no, ext_status,
                       payload, remark, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, 'RECEIVED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, docId, docNo, appCode, docType, extOrderNo, hash, reqId,
                    lng(payload, "warehouseId"), lng(payload, "ownerId"), lng(payload, "skuId"),
                    lng(payload, "locationId"), str(payload, "batchNo") == null ? "" : str(payload, "batchNo"),
                    dec(payload, "qty"), str(payload, "partnerCode") == null
                            ? (str(payload, "supplierCode") == null
                                ? (str(payload, "carrierCode") == null
                                    ? (str(payload, "customerCode") == null ? str(payload, "storeCode") : str(payload, "customerCode"))
                                    : str(payload, "carrierCode"))
                                : str(payload, "supplierCode"))
                            : str(payload, "partnerCode"),
                    docId, docNo, str(payload, "waybillNo"), null,
                    payloadJson, str(payload, "remark"), operator(), operator());
            Map<String, Object> result = action.apply(docId, docNo);
            if (result == null) result = Map.of();
            String finalStatus = str(result, "status") == null ? "RECEIVED" : str(result, "status");
            String partnerCode = str(result, "partnerCode");
            String waybillNo = str(result, "waybillNo");
            String extStatus = str(result, "extStatus");
            jdbcTemplate.update("""
                    UPDATE wms_v55_integration_doc
                    SET status = ?, partner_code = COALESCE(?, partner_code),
                        waybill_no = COALESCE(?, waybill_no), ext_status = ?,
                        update_by = ?, update_time = NOW()
                    WHERE id = ? AND deleted = 0
                    """, finalStatus, partnerCode, waybillNo, extStatus, operator(), docId);
            try {
                jdbcTemplate.update("""
                        INSERT INTO wms_open_order_map
                          (id, app_code, ext_order_no, doc_type, wms_doc_id, wms_doc_no, ext_status,
                           payload_hash, request_id, remark, create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                        """, IdWorker.getId(), appCode, extOrderNo, docType, docId, docNo,
                        extStatus, hash, reqId, "V5.5 " + docType, operator(), operator());
            } catch (DuplicateKeyException e) {
                Map<String, Object> raced = one("SELECT * FROM wms_open_order_map "
                        + "WHERE app_code = ? AND ext_order_no = ? AND doc_type = ? AND deleted = 0",
                        appCode, extOrderNo, docType);
                if (raced == null || !hash.equals(str(raced, "payload_hash"))) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "外部单号已存在且内容不一致：" + extOrderNo);
                }
                Map<String, Object> r = docDetail(String.valueOf(raced.get("wms_doc_no")));
                r.put("replayed", true);
                idempotentService.finish(reqId, r);
                return r;
            }
            Map<String, Object> out = docDetail(docNo);
            out.putAll(result);
            out.put("docId", String.valueOf(docId));
            out.put("docNo", docNo);
            out.put("payloadHash", hash);
            idempotentService.finish(reqId, out);
            return out;
        } catch (RuntimeException e) {
            releaseRequestId(reqId);
            throw e;
        }
    }

    /** 非建档写端点的 requestId 幂等包装（收货、审批、执行、通知发送、模板保存等） */
    public <T> T idempotent(String requestId, String action, Supplier<T> body) {
        String reqId = requireRequestId(requestId);
        Map<String, Object> replay = idempotentService.beginOrReplay(reqId, action, "");
        if (replay != null) {
            @SuppressWarnings("unchecked")
            T r = (T) replay;
            return r;
        }
        try {
            T result = body.get();
            @SuppressWarnings("unchecked")
            Map<String, Object> value = (Map<String, Object>) result;
            idempotentService.finish(reqId, value);
            return result;
        } catch (RuntimeException e) {
            releaseRequestId(reqId);
            throw e;
        }
    }

    private void releaseRequestId(String reqId) {
        try {
            jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", reqId);
        } catch (RuntimeException ignored) {
            // 清理失败不掩盖业务异常
        }
    }

    public static String requireRequestId(String requestId) {
        if (!StringUtils.hasText(requestId)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 必填");
        }
        return requestId.trim();
    }

    // ==================== 状态回传（复用 V3.3 wms_open_callback_task） ====================

    /** 入队回传任务；(app_code, wms_doc_id, event) 唯一键保证可重投不重复建任务 */
    public Map<String, Object> enqueueCallback(String appCode, String extOrderNo, String docType,
                                               Long wmsDocId, String wmsDocNo, String event,
                                               Map<String, Object> payload) {
        if (!StringUtils.hasText(event)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "event 必填");
        }
        Map<String, Object> exists = oneCamel("SELECT * FROM wms_open_callback_task "
                + "WHERE app_code = ? AND wms_doc_id = ? AND event = ? AND deleted = 0",
                appCode, wmsDocId, event);
        if (exists != null) {
            Map<String, Object> r = new LinkedHashMap<>(exists);
            r.put("replayed", true);
            return r;
        }
        jdbcTemplate.update("""
                INSERT IGNORE INTO wms_open_callback_task
                  (id, app_code, ext_order_no, doc_type, wms_doc_id, wms_doc_no, event, payload,
                   status, attempt, max_attempt, request_id, create_by, create_time, update_by, update_time, deleted)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, 5, ?, ?, NOW(), ?, NOW(), 0)
                """, IdWorker.getId(), appCode, extOrderNo, docType, wmsDocId, wmsDocNo, event,
                jsonOf(payload), "V55-" + event, operator(), operator());
        Map<String, Object> task = oneCamel("SELECT * FROM wms_open_callback_task "
                + "WHERE app_code = ? AND wms_doc_id = ? AND event = ? AND deleted = 0",
                appCode, wmsDocId, event);
        return task == null ? Map.of("status", "PENDING") : task;
    }

    public Map<String, Object> pullCallbacks(Map<String, Object> body) {
        String appCode = str(body, "appCode");
        int limit = pageSize(body);
        StringBuilder where = new StringBuilder(" WHERE status = 'PENDING' AND deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (StringUtils.hasText(appCode)) {
            where.append(" AND app_code = ? ");
            args.add(appCode);
        }
        args.add(limit);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_open_callback_task" + where
                + " ORDER BY create_time ASC LIMIT ?", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", records);
        out.put("total", count("SELECT COUNT(*) FROM wms_open_callback_task" + where,
                args.subList(0, args.size() - 1).toArray()));
        return out;
    }

    public Map<String, Object> ackCallback(Map<String, Object> body) {
        Long taskId = lng(body, "taskId");
        String status = str(body, "status");
        if (taskId == null || !List.of("SUCCESS", "FAILED").contains(status)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "taskId 必填且 status 必须为 SUCCESS/FAILED");
        }
        Map<String, Object> task = one("SELECT * FROM wms_open_callback_task WHERE id = ? AND deleted = 0", taskId);
        if (task == null) throw new BusinessException(BizCode.NOT_FOUND, "回传任务不存在：" + taskId);
        String delivered = "SUCCESS".equals(status) ? ", delivered_at = NOW()" : "";
        if (update("UPDATE wms_open_callback_task SET status = ?, attempt = attempt + 1, "
                + "last_attempt_at = NOW(), update_by = ?, update_time = NOW()" + delivered
                + " WHERE id = ? AND deleted = 0", status, operator(), taskId) != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "回传任务确认失败");
        }
        Map<String, Object> r = oneCamel("SELECT * FROM wms_open_callback_task WHERE id = ?", taskId);
        if ("SUCCESS".equals(status)) {
            updateDocExtStatus(str(task, "app_code"), str(task, "wms_doc_no"), str(task, "event"));
        }
        return r;
    }

    /** 重投：同一 (app_code, wms_doc_no, event) 只回传既有任务，不新建 */
    public Map<String, Object> replayCallback(Map<String, Object> body) {
        String appCode = str(body, "appCode");
        String docNo = str(body, "docNo");
        String event = str(body, "event");
        if (!StringUtils.hasText(appCode) || !StringUtils.hasText(docNo) || !StringUtils.hasText(event)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "appCode/docNo/event 必填");
        }
        Map<String, Object> task = oneCamel("SELECT * FROM wms_open_callback_task "
                + "WHERE app_code = ? AND wms_doc_no = ? AND event = ? AND deleted = 0",
                appCode, docNo, event);
        if (task == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "回传任务不存在：" + appCode + "/" + docNo + "/" + event);
        }
        Map<String, Object> r = new LinkedHashMap<>(task);
        r.put("replayed", true);
        return r;
    }

    public Map<String, Object> callbackPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "app_code", str(body, "appCode"), false);
        appendText(where, args, "status", str(body, "status"), false);
        appendText(where, args, "event", str(body, "event"), false);
        appendText(where, args, "wms_doc_no", str(body, "docNo"), false);
        int total = count("SELECT COUNT(*) FROM wms_open_callback_task" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_open_callback_task" + where
                + " ORDER BY create_time DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    private void updateDocExtStatus(String appCode, String docNo, String extStatus) {
        if (!StringUtils.hasText(appCode) || !StringUtils.hasText(docNo)) return;
        update("UPDATE wms_v55_integration_doc SET ext_status = ?, update_by = ?, update_time = NOW() "
                + "WHERE app_code = ? AND doc_no = ? AND deleted = 0", extStatus, operator(), appCode, docNo);
        update("UPDATE wms_open_order_map SET ext_status = ?, update_by = ?, update_time = NOW() "
                + "WHERE app_code = ? AND wms_doc_no = ? AND deleted = 0", extStatus, operator(), appCode, docNo);
    }

    // ==================== 集成单与对接方查询 ====================

    public Map<String, Object> docDetail(String docNo) {
        Map<String, Object> doc = one("SELECT * FROM wms_v55_integration_doc WHERE doc_no = ? AND deleted = 0", docNo);
        if (doc == null) throw new BusinessException(BizCode.NOT_FOUND, "集成单不存在：" + docNo);
        guardDocScope(doc);
        Map<String, Object> out = oneCamel("SELECT * FROM wms_v55_integration_doc WHERE doc_no = ? AND deleted = 0", docNo);
        out.put("callbacks", rows("SELECT * FROM wms_open_callback_task WHERE app_code = ? AND wms_doc_no = ? "
                + "AND deleted = 0 ORDER BY create_time", doc.get("app_code"), docNo));
        out.put("maps", rows("SELECT * FROM wms_open_order_map WHERE app_code = ? AND wms_doc_no = ? "
                + "AND deleted = 0", doc.get("app_code"), docNo));
        return out;
    }

    public Map<String, Object> docPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "doc_no", str(body, "docNo"), false);
        appendText(where, args, "app_code", str(body, "appCode"), false);
        appendText(where, args, "doc_type", str(body, "docType"), false);
        appendText(where, args, "status", str(body, "status"), false);
        appendText(where, args, "ext_order_no", str(body, "extOrderNo"), false);
        appendText(where, args, "waybill_no", str(body, "waybillNo"), false);
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            appendWarehouseScope(where, args, "warehouse_id");
        }
        appendOwnerScope(where, args, "owner_id", lng(body, "ownerId"), true);
        int total = count("SELECT COUNT(*) FROM wms_v55_integration_doc" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_v55_integration_doc" + where
                + " ORDER BY create_time DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    public Map<String, Object> partnerPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "app_code", str(body, "appCode"), false);
        appendText(where, args, "partner_type", str(body, "partnerType"), false);
        int total = count("SELECT COUNT(*) FROM wms_v55_partner" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_v55_partner" + where
                + " ORDER BY id LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    /** 状态条件跃迁（影响行数 = 1，否则 40001） */
    public void transition(String table, Long id, String expect, String next) {
        if (update("UPDATE " + table + " SET status = ?, update_by = ?, update_time = NOW() "
                + "WHERE id = ? AND status = ? AND deleted = 0", next, operator(), id, expect) != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "状态跃迁被拒：" + expect + " → " + next + "（单据不存在或已被其他操作处理）");
        }
    }

    // ==================== 通知模板与送达记录 ====================

    public Map<String, Object> templatePage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "template_code", str(body, "templateCode"), false);
        appendText(where, args, "channel", str(body, "channel"), false);
        int total = count("SELECT COUNT(*) FROM wms_v55_message_template" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_v55_message_template" + where
                + " ORDER BY id LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    public Map<String, Object> templateSave(Map<String, Object> body) {
        String code = str(body, "templateCode");
        String channel = str(body, "channel");
        String name = str(body, "templateName");
        String title = str(body, "title");
        String content = str(body, "content");
        if (!StringUtils.hasText(code) || !StringUtils.hasText(name) || !StringUtils.hasText(title)
                || !StringUtils.hasText(content) || !List.of("IN_SITE", "EMAIL", "SMS").contains(channel)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "templateCode/templateName/title/content/channel 必填且 channel 合法");
        }
        return idempotent(str(body, "requestId"), "V55_TPL_SAVE", () -> {
            Map<String, Object> exists = one("SELECT * FROM wms_v55_message_template "
                    + "WHERE template_code = ? AND channel = ? AND deleted = 0", code, channel);
            int status = body.get("status") == null ? 1 : Integer.parseInt(String.valueOf(body.get("status")));
            Long id;
            if (exists == null) {
                id = IdWorker.getId();
                jdbcTemplate.update("""
                        INSERT INTO wms_v55_message_template
                          (id, template_code, template_name, channel, title, content, status, remark,
                           create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                        """, id, code, name, channel, title, content, status, str(body, "remark"), operator(), operator());
            } else {
                id = toLong(exists.get("id"));
                jdbcTemplate.update("""
                        UPDATE wms_v55_message_template
                        SET template_name = ?, title = ?, content = ?, status = ?, remark = ?,
                            update_by = ?, update_time = NOW()
                        WHERE id = ? AND deleted = 0
                        """, name, title, content, status, str(body, "remark"), operator(), id);
            }
            Map<String, Object> r = oneCamel("SELECT * FROM wms_v55_message_template WHERE id = ?", id);
            r.put("saved", true);
            return r;
        });
    }

    public Map<String, Object> findTemplate(String code, String channel) {
        Map<String, Object> tpl = one("SELECT * FROM wms_v55_message_template "
                + "WHERE template_code = ? AND channel = ? AND status = 1 AND deleted = 0", code, channel);
        if (tpl == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "通知模板不存在或已停用：" + code + "/" + channel);
        }
        return tpl;
    }

    /** 只追加送达记录（无 deleted，查询不拼 deleted = 0） */
    public Map<String, Object> appendDelivery(String channel, String templateCode, String receiver,
                                              String title, String content, String status,
                                              String provider, String mockMessageId, String requestId,
                                              String refDocNo, String errorMsg) {
        long id = IdWorker.getId();
        String deliveryNo = nextNo("DLV");
        jdbcTemplate.update("""
                INSERT INTO wms_v55_notify_delivery
                  (id, delivery_no, channel, template_code, receiver, title, content, status, provider,
                   mock_message_id, request_id, ref_doc_no, error_msg, operator, operated_at,
                   create_by, create_time, update_by, update_time)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), ?, NOW())
                """, id, deliveryNo, channel, templateCode, receiver, title, content, status, provider,
                mockMessageId, requestId, refDocNo, errorMsg, operator(), operator(), operator());
        return oneCamel("SELECT * FROM wms_v55_notify_delivery WHERE id = ?", id);
    }

    public Map<String, Object> deliveryPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "channel", str(body, "channel"), false);
        appendText(where, args, "status", str(body, "status"), false);
        appendText(where, args, "template_code", str(body, "templateCode"), false);
        appendText(where, args, "receiver", str(body, "receiver"), false);
        int total = count("SELECT COUNT(*) FROM wms_v55_notify_delivery" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_v55_notify_delivery" + where
                + " ORDER BY operated_at DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    // ==================== 主数据与库存定位守卫 ====================

    public void guardScope(Long warehouseId, Long ownerId, boolean write) {
        if (warehouseId != null) {
            if (write) warehouseScopeGuard.assertWriteWarehouse(warehouseId);
            else warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        }
        if (ownerId != null) {
            if (write) ownerScopeGuard.assertOwnerAllowed(ownerId);
            else ownerScopeGuard.assertQueryAllowed(ownerId);
        }
    }

    private void guardDocScope(Map<String, Object> doc) {
        guardScope(toLong(doc.get("warehouse_id")), toLong(doc.get("owner_id")), false);
        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        if (allowedWhs != null && doc.get("warehouse_id") != null && !allowedWhs.contains(toLong(doc.get("warehouse_id")))) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "仓库越权");
        }
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        if (allowedOwners != null && doc.get("owner_id") != null && !allowedOwners.contains(toLong(doc.get("owner_id")))) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "货主越权");
        }
    }

    public void requireSupplier(String code) {
        if (!StringUtils.hasText(code) || count("SELECT COUNT(*) FROM wms_supplier WHERE supplier_code = ? "
                + "AND status = 1 AND deleted = 0", code) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "V5.2 供应商档案不存在或停用：" + code);
        }
    }

    public void requireCustomer(String code) {
        if (!StringUtils.hasText(code) || count("SELECT COUNT(*) FROM wms_customer WHERE customer_code = ? "
                + "AND status = 1 AND deleted = 0", code) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "V5.2 客户档案不存在或停用：" + code);
        }
    }

    public void requireCarrier(String code) {
        if (!StringUtils.hasText(code) || count("SELECT COUNT(*) FROM wms_carrier WHERE carrier_code = ? "
                + "AND status = 1 AND deleted = 0", code) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "V5.2 承运商档案不存在或停用：" + code);
        }
    }

    public void requireSku(Long skuId) {
        if (skuId == null || count("SELECT COUNT(*) FROM wms_sku WHERE id = ? AND deleted = 0", skuId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
        }
    }

    public void requireLocationInWarehouse(Long locationId, Long warehouseId) {
        if (locationId == null || count("SELECT COUNT(*) FROM wms_location WHERE id = ? AND warehouse_id = ? AND deleted = 0",
                locationId, warehouseId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "库位不属于指定仓库：" + locationId);
        }
    }

    /** 按五元业务键定位 OWNED 库存行（读库存库显式 schema） */
    public WmsInventory requireOwnedInventory(Long wh, Long owner, Long sku, Long loc, String batch) {
        List<WmsInventory> list = jdbcTemplate.query("""
                SELECT * FROM wms_inventory.wms_inventory
                WHERE warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ?
                  AND batch_no = ? AND owner_type = 'OWNED' AND deleted = 0
                """, (rs, i) -> {
            WmsInventory inv = new WmsInventory();
            inv.setId(rs.getLong("id"));
            inv.setWarehouseId(rs.getLong("warehouse_id"));
            inv.setOwnerId(rs.getLong("owner_id"));
            inv.setSkuId(rs.getLong("sku_id"));
            inv.setLocationId(rs.getLong("location_id"));
            inv.setBatchNo(rs.getString("batch_no"));
            inv.setOwnerType(rs.getString("owner_type"));
            inv.setQtyOnHand(rs.getBigDecimal("qty_on_hand"));
            inv.setQtyAllocated(rs.getBigDecimal("qty_allocated"));
            inv.setQtyLocked(rs.getBigDecimal("qty_locked"));
            inv.setQtyAvailable(rs.getBigDecimal("qty_available"));
            return inv;
        }, wh, owner, sku, loc, batch);
        if (list.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND,
                    "库存行不存在：" + wh + "/" + owner + "/" + sku + "/" + loc + "/" + batch);
        }
        return list.get(0);
    }

    public InventoryKey inventoryKey(Long wh, Long owner, Long sku, Long loc, String batch) {
        InventoryKey key = new InventoryKey();
        key.setWarehouseId(wh);
        key.setOwnerId(owner);
        key.setSkuId(sku);
        key.setLocationId(loc);
        key.setBatchNo(batch == null ? "" : batch);
        key.setOwnerType("OWNED");
        return key;
    }

    // ==================== 通用工具 ====================

    public int update(String sql, Object... args) {
        return jdbcTemplate.update(sql, args);
    }

    public int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    public Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 返回 camelCase 单行（供对外响应，id 与 *Id 字符串化） */
    public Map<String, Object> oneCamel(String sql, Object... args) {
        List<Map<String, Object>> list = rows(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    /** 返回 camelCase 键；id 与 *Id 一律字符串（雪花 ID 全程字符串，坑库 #33） */
    public List<Map<String, Object>> rows(String sql, Object... args) {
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

    public void appendOwnerScope(StringBuilder where, List<Object> args, String col, Long requested, boolean query) {
        if (requested != null) {
            if (query) ownerScopeGuard.assertQueryAllowed(requested);
            else ownerScopeGuard.assertOwnerAllowed(requested);
            where.append(" AND ").append(col).append(" = ? ");
            args.add(requested);
            return;
        }
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    public void appendWarehouseScope(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) { where.append(" AND 1 = 0 "); return; }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    public Object[] concat(List<Object> args, int limit, int offset) {
        List<Object> all = new ArrayList<>(args);
        all.add(limit);
        all.add(offset);
        return all.toArray();
    }

    public Map<String, Object> pageResult(int total, int pageNum, int pageSize, List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    public static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1
                : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    public static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return 10;
        return Math.min(200, Math.max(1, Integer.parseInt(String.valueOf(v).trim())));
    }

    public static String operator() {
        String u = com.wms_warehouse.common.context.UserContext.getUsername();
        return u == null ? "system" : u;
    }

    public static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    public static String str(Map<String, Object> b, String key) {
        if (b == null) return null;
        Object v = b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    public static Long lng(Map<String, Object> b, String key) {
        if (b == null) return null;
        Object v = b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    public static BigDecimal dec(Map<String, Object> b, String key) {
        if (b == null) return null;
        Object v = b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return new BigDecimal(String.valueOf(v).trim());
    }

    public static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    public static BigDecimal toDec(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    public static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
    }

    /** 标准化业务载荷的 SHA-256（排除 requestId 等幂等/跟踪字段，键排序保证顺序无关） */
    public static String payloadHash(Map<String, Object> payload) {
        try {
            String canonical = jsonOf(canonical(payload));
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "载荷摘要计算失败：" + e.getMessage());
        }
    }

    private static Object canonical(Object v) {
        if (v instanceof Map<?, ?> m) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            m.forEach((k, val) -> {
                String key = String.valueOf(k);
                if ("requestId".equals(key) || key.startsWith("_")) return;
                sorted.put(key, canonical(val));
            });
            return sorted;
        }
        if (v instanceof Collection<?> c) {
            List<Object> list = new ArrayList<>();
            for (Object o : c) list.add(canonical(o));
            return list;
        }
        return v;
    }

    /** 简易确定性 JSON 序列化（用于载荷落库与摘要计算，不引入额外依赖） */
    public static String jsonOf(Object v) {
        StringBuilder sb = new StringBuilder();
        writeJson(v, sb);
        return sb.toString();
    }

    private static void writeJson(Object v, StringBuilder sb) {
        if (v == null) { sb.append("null"); return; }
        if (v instanceof Map<?, ?> m) {
            sb.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) sb.append(',');
                first = false;
                writeJson(String.valueOf(e.getKey()), sb);
                sb.append(':');
                writeJson(e.getValue(), sb);
            }
            sb.append('}');
            return;
        }
        if (v instanceof Collection<?> c) {
            sb.append('[');
            boolean first = true;
            for (Object o : c) {
                if (!first) sb.append(',');
                first = false;
                writeJson(o, sb);
            }
            sb.append(']');
            return;
        }
        if (v instanceof Number || v instanceof Boolean) {
            sb.append(v);
            return;
        }
        sb.append('"');
        for (char ch : String.valueOf(v).toCharArray()) {
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(ch);
            }
        }
        sb.append('"');
    }
}
