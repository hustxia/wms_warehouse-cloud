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
 * M15-12 WebService（SOAP）独立适配层：仅老 ERP 场景按需实现，XML Envelope ⇄ 标准载荷，
 * 只追加 wms_v55_soap_log；不做 EDI 报文转换。
 */
@Component
public class V55SoapAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-SOAP";
    private static final List<String> DOC_TYPES = List.of("SOAP_LEGACY_IN");

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "老 ERP WebService"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if (!"SOAP_LEGACY_IN".equals(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SOAP 适配器不支持单据类型：" + docType);
        }
        String soapAction = V55CoreService.str(body, "soapAction");
        String requestXml = V55CoreService.str(body, "xml");
        Map<String, Object> parsed = V55SoapXml.parseEnvelope(requestXml);
        String extOrderNo = V55CoreService.str(parsed, "extOrderNo");
        Long warehouseId = V55CoreService.lng(parsed, "warehouseId");
        Long ownerId = V55CoreService.lng(parsed, "ownerId");
        Long skuId = V55CoreService.lng(parsed, "skuId");
        Long locationId = V55CoreService.lng(parsed, "locationId");
        var qty = V55CoreService.dec(parsed, "qty");
        if (extOrderNo == null || warehouseId == null || ownerId == null || skuId == null
                || locationId == null || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "SOAP Envelope 缺少 extOrderNo/warehouseId/ownerId/skuId/locationId/qty(>0)");
        }
        core.guardScope(warehouseId, ownerId, true);
        core.requireSku(skuId);
        core.requireLocationInWarehouse(locationId, warehouseId);
        core.requireSupplier(V55CoreService.str(parsed, "supplierCode"));
        String reqId = V55CoreService.requireRequestId(V55CoreService.str(body, "requestId"));
        String action = soapAction == null ? "urn:wms:SoapPurchaseIn" : soapAction;

        String[] docNoBox = new String[1];
        String[] statusBox = new String[1];
        Map<String, Object> result = core.acceptDoc(APP_CODE, "SOAP_LEGACY_IN", "V55-SOAP", extOrderNo,
                reqId, parsed, (docId, docNo) -> {
                    docNoBox[0] = docNo;
                    statusBox[0] = "ACCEPTED";
                    String responseXml = V55SoapXml.responseEnvelope(action, "ACCEPTED", docNo, "SOAP 载荷已受理");
                    core.update("""
                            INSERT INTO wms_v55_soap_log
                              (id, soap_no, doc_id, soap_action, request_xml, response_xml, status,
                               request_id, operator, operated_at, create_by, create_time, update_by, update_time)
                            VALUES (?, ?, ?, ?, ?, ?, 'SUCCESS', ?, ?, NOW(), ?, NOW(), ?, NOW())
                            """, IdWorker.getId(), V55CoreService.nextNo("SOAP"), docId, action,
                            requestXml, responseXml, reqId, V55CoreService.operator(),
                            V55CoreService.operator(), V55CoreService.operator());
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "ACCEPTED");
                    r.put("partnerCode", V55CoreService.str(parsed, "supplierCode"));
                    r.put("extStatus", "SOAP_ACCEPTED");
                    return r;
                });
        Map<String, Object> out = new LinkedHashMap<>(result);
        out.put("soapAction", action);
        out.put("responseXml", V55SoapXml.responseEnvelope(action,
                statusBox[0] == null ? "ACCEPTED" : statusBox[0], docNoBox[0], "SOAP 载荷已受理"));
        return out;
    }

    public Map<String, Object> logPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        core.appendText(where, args, "soap_action", V55CoreService.str(body, "soapAction"), false);
        core.appendText(where, args, "status", V55CoreService.str(body, "status"), false);
        core.appendText(where, args, "request_id", V55CoreService.str(body, "requestId"), false);
        int total = core.count("SELECT COUNT(*) FROM wms_v55_soap_log" + where, args.toArray());
        int pn = V55CoreService.pageNum(body), ps = V55CoreService.pageSize(body);
        List<Map<String, Object>> records = core.rows("SELECT * FROM wms_v55_soap_log" + where
                + " ORDER BY operated_at DESC LIMIT ? OFFSET ?", core.concat(args, ps, (pn - 1) * ps));
        return core.pageResult(total, pn, ps, records);
    }
}
