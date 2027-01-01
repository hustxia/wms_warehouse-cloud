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
 * M15-5 SRM 供应商协同适配层：到货预约（SRM_APPOINT）与 ASN 提前发货通知（SRM_ASN）。
 * 供应商档案来自 V5.2 wms_supplier；不直接改库存。
 */
@Component
public class V55SrmAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-SRM";
    private static final List<String> DOC_TYPES = List.of("SRM_APPOINT", "SRM_ASN");

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "SRM 供应商协同"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if ("SRM_APPOINT".equals(docType)) return appointment(body);
        if ("SRM_ASN".equals(docType)) return asn(body);
        throw new BusinessException(BizCode.BIZ_FAIL, "SRM 适配器不支持单据类型：" + docType);
    }

    public Map<String, Object> appointment(Map<String, Object> body) {
        String supplierCode = V55CoreService.str(body, "supplierCode");
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        String appointmentTime = V55CoreService.str(body, "appointmentTime");
        core.requireSupplier(supplierCode);
        core.guardScope(warehouseId, null, true);
        if (warehouseId == null || appointmentTime == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/appointmentTime 必填");
        }
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, "SRM_APPOINT", "V55-SRM-AP", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "ACCEPTED");
                    r.put("partnerCode", supplierCode);
                    r.put("extStatus", "APPOINTED");
                    r.put("dockNo", V55CoreService.str(body, "dockNo"));
                    r.put("appointmentTime", appointmentTime);
                    return r;
                });
    }

    public Map<String, Object> asn(Map<String, Object> body) {
        String supplierCode = V55CoreService.str(body, "supplierCode");
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        Long skuId = V55CoreService.lng(body, "skuId");
        var qty = V55CoreService.dec(body, "qty");
        String appointmentNo = V55CoreService.str(body, "appointmentNo");
        core.requireSupplier(supplierCode);
        core.guardScope(warehouseId, ownerId, true);
        if (warehouseId == null || ownerId == null || skuId == null || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ASN 要求 warehouseId/ownerId/skuId/qty(>0)");
        }
        core.requireSku(skuId);
        if (appointmentNo != null) {
            Map<String, Object> appt = core.one("SELECT * FROM wms_v55_integration_doc "
                    + "WHERE doc_no = ? AND app_code = ? AND doc_type = 'SRM_APPOINT' AND deleted = 0",
                    appointmentNo, APP_CODE);
            if (appt == null) throw new BusinessException(BizCode.NOT_FOUND, "SRM 预约单不存在：" + appointmentNo);
            if (!supplierCode.equals(String.valueOf(appt.get("partner_code")))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "ASN 供应商与预约单不一致");
            }
        }
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, "SRM_ASN", "V55-SRM-ASN", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "ACCEPTED");
                    r.put("partnerCode", supplierCode);
                    r.put("extStatus", "ASN_RECEIVED");
                    return r;
                });
    }
}
