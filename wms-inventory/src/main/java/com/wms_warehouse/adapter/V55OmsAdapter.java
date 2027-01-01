package com.wms_warehouse.adapter;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.service.V55CoreService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M15-2 OMS 订单接入适配层：订单下发 + 状态回传（入 wms_open_callback_task，可重投）。
 */
@Component
public class V55OmsAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-OMS";
    private static final List<String> DOC_TYPES = List.of("OMS_ORDER");
    private static final List<String> EVENTS = List.of("ACCEPTED", "ALLOCATED", "PICKED", "SHIPPED", "CANCELLED");

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "OMS 订单管理"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if (!"OMS_ORDER".equals(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "OMS 适配器不支持单据类型：" + docType);
        }
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        Long skuId = V55CoreService.lng(body, "skuId");
        if (warehouseId == null || ownerId == null || skuId == null || V55CoreService.dec(body, "qty") == null
                || V55CoreService.dec(body, "qty").signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "OMS 订单要求 warehouseId/ownerId/skuId/qty(>0)");
        }
        core.guardScope(warehouseId, ownerId, true);
        core.requireSku(skuId);
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, "OMS_ORDER", "V55-OMS", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "ACCEPTED");
                    r.put("partnerCode", V55CoreService.str(body, "shopCode"));
                    r.put("extStatus", "ACCEPTED");
                    Map<String, Object> cb = core.enqueueCallback(APP_CODE, extOrderNo, "OMS_ORDER",
                            docId, docNo, "ACCEPTED", Map.of("docNo", docNo, "extOrderNo", extOrderNo, "status", "ACCEPTED"));
                    r.put("callback", cb);
                    return r;
                });
    }

    /** OMS 状态回传：按 (app_code, wms_doc_id, event) 挡重，重复提交返回既有任务（可重投） */
    public Map<String, Object> status(Map<String, Object> body) {
        String docNo = V55CoreService.str(body, "docNo");
        String event = V55CoreService.str(body, "event");
        if (docNo == null || !EVENTS.contains(event)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "docNo 必填且 event 必须为 " + EVENTS);
        }
        Map<String, Object> doc = core.one("SELECT * FROM wms_v55_integration_doc "
                + "WHERE doc_no = ? AND app_code = ? AND doc_type = 'OMS_ORDER' AND deleted = 0", docNo, APP_CODE);
        if (doc == null) throw new BusinessException(BizCode.NOT_FOUND, "OMS 订单不存在：" + docNo);
        core.guardScope(V55CoreService.toLong(doc.get("warehouse_id")), V55CoreService.toLong(doc.get("owner_id")), true);
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_OMS_STATUS", () -> {
            Map<String, Object> cb = core.enqueueCallback(APP_CODE, String.valueOf(doc.get("ext_order_no")),
                    "OMS_ORDER", V55CoreService.toLong(doc.get("id")), docNo, event,
                    Map.of("docNo", docNo, "event", event, "extStatus", event));
            core.update("UPDATE wms_v55_integration_doc SET ext_status = ?, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0", event, V55CoreService.operator(), doc.get("id"));
            core.update("UPDATE wms_open_order_map SET ext_status = ?, update_by = ?, update_time = NOW() "
                    + "WHERE app_code = ? AND wms_doc_no = ? AND deleted = 0", event, V55CoreService.operator(), APP_CODE, docNo);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("docNo", docNo);
            r.put("event", event);
            r.put("callback", cb);
            return r;
        });
    }
}
