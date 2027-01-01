package com.wms_warehouse.adapter;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.service.V55CoreService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M15-3 TMS 发运交接适配层：发运单、面单回传、轨迹回传（只追加 wms_v55_tms_trace）。
 * 承运商档案来自 V5.2 wms_carrier；不直接改库存。
 */
@Component
public class V55TmsAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-TMS";
    private static final List<String> DOC_TYPES = List.of("TMS_SHIPMENT");
    private static final List<String> TRACE_STATUSES =
            List.of("CREATED", "PICKED_UP", "IN_TRANSIT", "DELIVERED", "EXCEPTION");

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "TMS 运输管理"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if (!"TMS_SHIPMENT".equals(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "TMS 适配器不支持单据类型：" + docType);
        }
        String carrierCode = V55CoreService.str(body, "carrierCode");
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        core.requireCarrier(carrierCode);
        core.guardScope(warehouseId, ownerId, true);
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        String waybillNo = V55CoreService.str(body, "waybillNo") == null
                ? V55CoreService.nextNo("WB") : V55CoreService.str(body, "waybillNo");
        return core.acceptDoc(APP_CODE, "TMS_SHIPMENT", "V55-TMS", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    appendTrace(docId, waybillNo, carrierCode, "CREATED",
                            java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")),
                            V55CoreService.str(body, "traceLocation"), "发运单创建：" + extOrderNo);
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "DONE");
                    r.put("partnerCode", carrierCode);
                    r.put("waybillNo", waybillNo);
                    r.put("extStatus", "CREATED");
                    return r;
                });
    }

    /** 面单回传（同一运单重复提交按 requestId 幂等，不新增轨迹） */
    public Map<String, Object> waybill(Map<String, Object> body) {
        String waybillNo = V55CoreService.str(body, "waybillNo");
        String labelCode = V55CoreService.str(body, "labelCode");
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        if (waybillNo == null || labelCode == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "waybillNo/labelCode 必填");
        }
        Map<String, Object> doc = findByWaybillOrExt(waybillNo, extOrderNo);
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_TMS_WAYBILL", () -> {
            core.update("UPDATE wms_v55_integration_doc SET waybill_no = ?, ext_status = 'WAYBILL_PRINTED', "
                    + "update_by = ?, update_time = NOW() WHERE id = ? AND deleted = 0",
                    waybillNo, V55CoreService.operator(), doc.get("id"));
            Map<String, Object> cb = core.enqueueCallback(APP_CODE, String.valueOf(doc.get("ext_order_no")),
                    "TMS_SHIPMENT", V55CoreService.toLong(doc.get("id")), String.valueOf(doc.get("doc_no")),
                    "SHIPPED", Map.of("waybillNo", waybillNo, "labelCode", labelCode));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("docNo", String.valueOf(doc.get("doc_no")));
            r.put("waybillNo", waybillNo);
            r.put("labelCode", labelCode);
            r.put("callback", cb);
            return r;
        });
    }

    /** 轨迹回传：只追加 wms_v55_tms_trace，唯一键 (waybill_no, trace_status, trace_time) 挡重 */
    public Map<String, Object> trace(Map<String, Object> body) {
        String waybillNo = V55CoreService.str(body, "waybillNo");
        String traceStatus = V55CoreService.str(body, "traceStatus");
        String carrierCode = V55CoreService.str(body, "carrierCode");
        String traceTime = V55CoreService.str(body, "traceTime");
        if (waybillNo == null || !TRACE_STATUSES.contains(traceStatus)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "waybillNo 必填且 traceStatus 必须为 " + TRACE_STATUSES);
        }
        Map<String, Object> doc = findByWaybillOrExt(waybillNo, V55CoreService.str(body, "extOrderNo"));
        final String carrier = carrierCode == null ? String.valueOf(doc.get("partner_code")) : carrierCode;
        core.requireCarrier(carrier);
        String time = traceTime == null
                ? java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                : traceTime;
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_TMS_TRACE", () -> {
            Map<String, Object> exists = core.oneCamel("SELECT * FROM wms_v55_tms_trace "
                    + "WHERE waybill_no = ? AND trace_status = ? AND trace_time = ?", waybillNo, traceStatus, time);
            if (exists != null) {
                Map<String, Object> r = new LinkedHashMap<>(exists);
                r.put("replayed", true);
                return r;
            }
            Map<String, Object> r = appendTrace(V55CoreService.toLong(doc.get("id")), waybillNo,
                    carrier, traceStatus, time, V55CoreService.str(body, "traceLocation"), V55CoreService.str(body, "remark"));
            core.update("UPDATE wms_v55_integration_doc SET ext_status = ?, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0", traceStatus, V55CoreService.operator(), doc.get("id"));
            return r;
        });
    }

    public Map<String, Object> tracePage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        core.appendText(where, args, "waybill_no", V55CoreService.str(body, "waybillNo"), false);
        core.appendText(where, args, "carrier_code", V55CoreService.str(body, "carrierCode"), false);
        core.appendText(where, args, "trace_status", V55CoreService.str(body, "traceStatus"), false);
        int total = core.count("SELECT COUNT(*) FROM wms_v55_tms_trace" + where, args.toArray());
        int pn = V55CoreService.pageNum(body), ps = V55CoreService.pageSize(body);
        List<Map<String, Object>> records = core.rows("SELECT * FROM wms_v55_tms_trace" + where
                + " ORDER BY trace_time DESC LIMIT ? OFFSET ?", core.concat(args, ps, (pn - 1) * ps));
        return core.pageResult(total, pn, ps, records);
    }

    private Map<String, Object> findByWaybillOrExt(String waybillNo, String extOrderNo) {
        Map<String, Object> doc = waybillNo == null ? null
                : core.one("SELECT * FROM wms_v55_integration_doc WHERE app_code = ? AND doc_type = 'TMS_SHIPMENT' "
                + "AND waybill_no = ? AND deleted = 0", APP_CODE, waybillNo);
        if (doc == null && extOrderNo != null) {
            doc = core.one("SELECT * FROM wms_v55_integration_doc WHERE app_code = ? AND doc_type = 'TMS_SHIPMENT' "
                    + "AND ext_order_no = ? AND deleted = 0", APP_CODE, extOrderNo);
        }
        if (doc == null) throw new BusinessException(BizCode.NOT_FOUND, "TMS 发运单不存在：" + waybillNo);
        core.guardScope(V55CoreService.toLong(doc.get("warehouse_id")), V55CoreService.toLong(doc.get("owner_id")), true);
        return doc;
    }

    private Map<String, Object> appendTrace(Long docId, String waybillNo, String carrierCode,
                                            String traceStatus, String time, String location, String remark) {
        long id = IdWorker.getId();
        String traceNo = V55CoreService.nextNo("TR");
        core.update("""
                INSERT IGNORE INTO wms_v55_tms_trace
                  (id, trace_no, doc_id, waybill_no, carrier_code, trace_status, trace_location,
                   trace_time, remark, operator, operated_at, create_by, create_time, update_by, update_time)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), ?, NOW())
                """, id, traceNo, docId, waybillNo, carrierCode, traceStatus, location, time, remark,
                V55CoreService.operator(), V55CoreService.operator(), V55CoreService.operator());
        Map<String, Object> r = core.oneCamel("SELECT * FROM wms_v55_tms_trace "
                + "WHERE waybill_no = ? AND trace_status = ? ORDER BY id DESC LIMIT 1", waybillNo, traceStatus);
        return r == null ? Map.of("traceNo", traceNo, "status", traceStatus) : r;
    }
}
