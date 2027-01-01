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
 * M15-6 电商平台集成适配层：平台订单下发（ECOM_ORDER）+ 发货回传（回调任务 SHIPPED）。
 */
@Component
public class V55EcomAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-ECOM";
    private static final List<String> DOC_TYPES = List.of("ECOM_ORDER");
    private static final List<String> PLATFORMS = List.of("TAOBAO", "JD", "DOUYIN", "PDD", "XIAOHONGSHU", "OTHER");

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "电商平台"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if (!"ECOM_ORDER".equals(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "电商平台适配器不支持单据类型：" + docType);
        }
        String platformCode = V55CoreService.str(body, "platformCode");
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        Long skuId = V55CoreService.lng(body, "skuId");
        var qty = V55CoreService.dec(body, "qty");
        if (!PLATFORMS.contains(platformCode) || warehouseId == null || ownerId == null
                || skuId == null || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "平台订单要求 platformCode∈" + PLATFORMS + "、warehouseId/ownerId/skuId/qty(>0)");
        }
        core.guardScope(warehouseId, ownerId, true);
        core.requireSku(skuId);
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, "ECOM_ORDER", "V55-ECOM", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "ACCEPTED");
                    r.put("partnerCode", platformCode);
                    r.put("extStatus", "ACCEPTED");
                    r.put("callback", core.enqueueCallback(APP_CODE, extOrderNo, "ECOM_ORDER",
                            docId, docNo, "ACCEPTED", Map.of("docNo", docNo, "platformCode", platformCode)));
                    return r;
                });
    }

    /** 发货回传：记录运单号与承运商，入回调任务 SHIPPED（可重投） */
    public Map<String, Object> shipping(Map<String, Object> body) {
        String waybillNo = V55CoreService.str(body, "waybillNo");
        String carrierCode = V55CoreService.str(body, "carrierCode");
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        String docNo = V55CoreService.str(body, "docNo");
        if (waybillNo == null || carrierCode == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "waybillNo/carrierCode 必填");
        }
        core.requireCarrier(carrierCode);
        Map<String, Object> doc = docNo != null
                ? core.one("SELECT * FROM wms_v55_integration_doc WHERE doc_no = ? AND app_code = ? AND doc_type = 'ECOM_ORDER' AND deleted = 0",
                        docNo, APP_CODE)
                : core.one("SELECT * FROM wms_v55_integration_doc WHERE ext_order_no = ? AND app_code = ? AND doc_type = 'ECOM_ORDER' AND deleted = 0",
                        extOrderNo, APP_CODE);
        if (doc == null) throw new BusinessException(BizCode.NOT_FOUND, "平台订单不存在：" + docNo);
        core.guardScope(V55CoreService.toLong(doc.get("warehouse_id")), V55CoreService.toLong(doc.get("owner_id")), true);
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_ECOM_SHIP", () -> {
            core.update("UPDATE wms_v55_integration_doc SET waybill_no = ?, ext_status = 'SHIPPED', "
                    + "update_by = ?, update_time = NOW() WHERE id = ? AND deleted = 0",
                    waybillNo, V55CoreService.operator(), doc.get("id"));
            Map<String, Object> cb = core.enqueueCallback(APP_CODE, String.valueOf(doc.get("ext_order_no")),
                    "ECOM_ORDER", V55CoreService.toLong(doc.get("id")), String.valueOf(doc.get("doc_no")),
                    "SHIPPED", Map.of("waybillNo", waybillNo, "carrierCode", carrierCode));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("docNo", String.valueOf(doc.get("doc_no")));
            r.put("waybillNo", waybillNo);
            r.put("carrierCode", carrierCode);
            r.put("callback", cb);
            return r;
        });
    }
}
