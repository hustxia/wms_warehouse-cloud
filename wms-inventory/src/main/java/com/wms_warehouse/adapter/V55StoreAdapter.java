package com.wms_warehouse.adapter;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.service.V55CoreService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M15-7 门店系统集成适配层：门店补货单与门店调拨单下发；调拨出库执行经 InventoryCoreService。
 */
@Component
public class V55StoreAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-STORE";
    private static final List<String> DOC_TYPES = List.of("STORE_REPLENISH", "STORE_TRANSFER");
    private static final String TXN_STORE_TRANSFER_OUT = "STORE_TRANSFER_OUT";

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "门店系统"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if ("STORE_REPLENISH".equals(docType)) return replenish(body);
        if ("STORE_TRANSFER".equals(docType)) return transfer(body);
        throw new BusinessException(BizCode.BIZ_FAIL, "门店系统适配器不支持单据类型：" + docType);
    }

    private Map<String, Object> commonAccept(String docType, String prefix, String extStatus,
                                             Map<String, Object> body) {
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        Long skuId = V55CoreService.lng(body, "skuId");
        BigDecimal qty = V55CoreService.dec(body, "qty");
        String storeCode = V55CoreService.str(body, "storeCode");
        if (warehouseId == null || ownerId == null || skuId == null || qty == null || qty.signum() <= 0
                || storeCode == null) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "门店单据要求 warehouseId/ownerId/skuId/storeCode/qty(>0)");
        }
        core.guardScope(warehouseId, ownerId, true);
        core.requireSku(skuId);
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, docType, prefix, extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "ACCEPTED");
                    r.put("partnerCode", storeCode);
                    r.put("extStatus", extStatus);
                    return r;
                });
    }

    public Map<String, Object> replenish(Map<String, Object> body) {
        return commonAccept("STORE_REPLENISH", "V55-STORE-RP", "REPLENISH_ACCEPTED", body);
    }

    public Map<String, Object> transfer(Map<String, Object> body) {
        if (V55CoreService.str(body, "toStoreCode") == null
                || V55CoreService.str(body, "toStoreCode").equals(V55CoreService.str(body, "storeCode"))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "门店调拨要求 toStoreCode 且与 storeCode 不同");
        }
        return commonAccept("STORE_TRANSFER", "V55-STORE-TF", "TRANSFER_ACCEPTED", body);
    }

    /** 门店调拨出库执行：经 InventoryCoreService 扣减库存并写 STORE_TRANSFER_OUT 流水 */
    public Map<String, Object> transferExecute(Map<String, Object> body) {
        String docNo = V55CoreService.str(body, "docNo");
        if (docNo == null) throw new BusinessException(BizCode.BIZ_FAIL, "docNo 必填");
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_STORE_TF_EXEC", () -> {
            Map<String, Object> doc = core.one("SELECT * FROM wms_v55_integration_doc "
                    + "WHERE doc_no = ? AND app_code = ? AND doc_type = 'STORE_TRANSFER' AND deleted = 0",
                    docNo, APP_CODE);
            if (doc == null) throw new BusinessException(BizCode.NOT_FOUND, "门店调拨单不存在：" + docNo);
            core.guardScope(V55CoreService.toLong(doc.get("warehouse_id")), V55CoreService.toLong(doc.get("owner_id")), true);
            Long id = V55CoreService.toLong(doc.get("id"));
            core.transition("wms_v55_integration_doc", id, "ACCEPTED", "DONE");
            try {
                var inv = core.requireOwnedInventory(
                        V55CoreService.toLong(doc.get("warehouse_id")),
                        V55CoreService.toLong(doc.get("owner_id")),
                        V55CoreService.toLong(doc.get("sku_id")),
                        V55CoreService.toLong(doc.get("location_id")),
                        String.valueOf(doc.get("batch_no") == null ? "" : doc.get("batch_no")));
                BigDecimal qty = V55CoreService.toDec(doc.get("qty"));
                core.inventoryCoreService.decreaseOnHand(inv.getId(), qty, TXN_STORE_TRANSFER_OUT,
                        docNo, "V5.5 门店调拨出库");
                core.update("UPDATE wms_v55_integration_doc SET ext_status = 'DONE', update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND deleted = 0", V55CoreService.operator(), id);
                core.update("UPDATE wms_open_order_map SET ext_status = 'DONE', update_by = ?, update_time = NOW() "
                        + "WHERE app_code = ? AND wms_doc_no = ? AND deleted = 0",
                        V55CoreService.operator(), APP_CODE, docNo);
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("docNo", docNo);
                r.put("status", "DONE");
                r.put("inventoryId", String.valueOf(inv.getId()));
                r.put("qty", V55CoreService.plain(qty));
                r.put("txnType", TXN_STORE_TRANSFER_OUT);
                return r;
            } catch (RuntimeException e) {
                core.update("UPDATE wms_v55_integration_doc SET status = 'ACCEPTED', update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND status = 'DONE' AND deleted = 0", V55CoreService.operator(), id);
                throw e;
            }
        });
    }
}
