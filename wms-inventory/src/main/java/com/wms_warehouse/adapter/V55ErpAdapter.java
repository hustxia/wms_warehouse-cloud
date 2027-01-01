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
 * M15-1 ERP 适配层：采购入库单（接收 + 经 InventoryCoreService 收货上架）与主数据同步。
 * 外部单号映射复用 V3.3 wms_open_order_map，三层幂等由 V55CoreService 统一承接。
 */
@Component
public class V55ErpAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-ERP";
    private static final List<String> DOC_TYPES = List.of("ERP_PURCHASE_IN", "ERP_MASTER");
    private static final List<String> MASTER_TYPES = List.of("SKU", "SUPPLIER", "CUSTOMER", "CARRIER");
    private static final List<String> TXN_ERP_PURCHASE_IN = List.of("ERP_PURCHASE_IN");

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "ERP 企业资源计划"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if ("ERP_PURCHASE_IN".equals(docType)) return purchaseIn(body);
        if ("ERP_MASTER".equals(docType)) return masterSync(body);
        throw new BusinessException(BizCode.BIZ_FAIL, "ERP 适配器不支持单据类型：" + docType);
    }

    /** 采购入库单接收（不直接动库存；收货动作在 /erp/purchase-in/receive 经库存核心完成） */
    public Map<String, Object> purchaseIn(Map<String, Object> body) {
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        Long skuId = V55CoreService.lng(body, "skuId");
        Long locationId = V55CoreService.lng(body, "locationId");
        BigDecimal qty = V55CoreService.dec(body, "qty");
        String supplierCode = V55CoreService.str(body, "supplierCode");
        String batchNo = V55CoreService.str(body, "batchNo") == null ? "" : V55CoreService.str(body, "batchNo");
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        if (warehouseId == null || ownerId == null || skuId == null || locationId == null
                || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "ERP 采购入库要求 warehouseId/ownerId/skuId/locationId/qty(>0)");
        }
        core.guardScope(warehouseId, ownerId, true);
        core.requireSku(skuId);
        core.requireLocationInWarehouse(locationId, warehouseId);
        core.requireSupplier(supplierCode);
        return core.acceptDoc(APP_CODE, "ERP_PURCHASE_IN", "V55-ERP", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "RECEIVED");
                    r.put("partnerCode", supplierCode);
                    r.put("extStatus", "RECEIVED");
                    return r;
                });
    }

    /** 采购入库收货：唯一库存写入口 InventoryCoreService + ERP_PURCHASE_IN 流水，状态占位失败补偿 */
    public Map<String, Object> purchaseInReceive(Map<String, Object> body) {
        String docNo = V55CoreService.str(body, "docNo");
        if (docNo == null) throw new BusinessException(BizCode.BIZ_FAIL, "docNo 必填");
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_ERP_RECEIVE", () -> {
            Map<String, Object> doc = core.one("SELECT * FROM wms_v55_integration_doc "
                    + "WHERE doc_no = ? AND app_code = ? AND doc_type = 'ERP_PURCHASE_IN' AND deleted = 0", docNo, APP_CODE);
            if (doc == null) throw new BusinessException(BizCode.NOT_FOUND, "ERP 采购入库单不存在：" + docNo);
            core.guardScope(V55CoreService.toLong(doc.get("warehouse_id")), V55CoreService.toLong(doc.get("owner_id")), true);
            Long id = V55CoreService.toLong(doc.get("id"));
            core.transition("wms_v55_integration_doc", id, "RECEIVED", "DONE");
            try {
                BigDecimal qty = V55CoreService.toDec(doc.get("qty"));
                if (qty.signum() <= 0) throw new BusinessException(BizCode.BIZ_FAIL, "采购入库数量必须大于 0");
                var inv = core.inventoryCoreService.increaseOnHand(
                        core.inventoryKey(V55CoreService.toLong(doc.get("warehouse_id")),
                                V55CoreService.toLong(doc.get("owner_id")),
                                V55CoreService.toLong(doc.get("sku_id")),
                                V55CoreService.toLong(doc.get("location_id")),
                                String.valueOf(doc.get("batch_no") == null ? "" : doc.get("batch_no"))),
                        qty, TXN_ERP_PURCHASE_IN.get(0), docNo, "V5.5 ERP 采购入库收货");
                core.update("UPDATE wms_v55_integration_doc SET ext_status = 'DONE', update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND deleted = 0", V55CoreService.operator(), id);
                core.update("UPDATE wms_open_order_map SET ext_status = 'DONE', update_by = ?, update_time = NOW() "
                        + "WHERE app_code = ? AND wms_doc_no = ? AND deleted = 0",
                        V55CoreService.operator(), APP_CODE, docNo);
                core.enqueueCallback(APP_CODE, String.valueOf(doc.get("ext_order_no")), "ERP_PURCHASE_IN",
                        id, docNo, "SHIPPED", Map.of("docNo", docNo, "status", "DONE", "qty", V55CoreService.plain(qty)));
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("docNo", docNo);
                r.put("status", "DONE");
                r.put("inventoryId", String.valueOf(inv.getId()));
                r.put("qty", V55CoreService.plain(qty));
                r.put("txnType", TXN_ERP_PURCHASE_IN.get(0));
                return r;
            } catch (RuntimeException e) {
                core.update("UPDATE wms_v55_integration_doc SET status = 'RECEIVED', update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND status = 'DONE' AND deleted = 0", V55CoreService.operator(), id);
                throw e;
            }
        });
    }

    /** ERP 主数据同步（SKU / V5.2 供应商 / 客户 / 承运商，按编码 upsert） */
    public Map<String, Object> masterSync(Map<String, Object> body) {
        String masterType = V55CoreService.str(body, "masterType");
        String code = V55CoreService.str(body, "masterCode");
        String name = V55CoreService.str(body, "masterName");
        if (!MASTER_TYPES.contains(masterType) || code == null || name == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "masterType 必须为 " + MASTER_TYPES + "，且 masterCode/masterName 必填");
        }
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, "ERP_MASTER", "V55-MST", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    upsertMaster(masterType, code, name, body);
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("status", "DONE");
                    r.put("partnerCode", code);
                    r.put("extStatus", masterType + ":SYNCED");
                    r.put("masterType", masterType);
                    r.put("masterCode", code);
                    return r;
                });
    }

    private void upsertMaster(String type, String code, String name, Map<String, Object> body) {
        String remark = V55CoreService.str(body, "remark");
        switch (type) {
            case "SKU" -> core.update("""
                    INSERT INTO wms_sku (id, sku_code, sku_name, spec, unit, status)
                    VALUES (?, ?, ?, ?, ?, 1)
                    ON DUPLICATE KEY UPDATE sku_name = VALUES(sku_name), spec = VALUES(spec), unit = VALUES(unit), status = 1
                    """, IdWorker.getId(), code, name, V55CoreService.str(body, "spec"), V55CoreService.str(body, "unit"));
            case "SUPPLIER" -> core.update("""
                    INSERT INTO wms_supplier
                      (id, supplier_code, supplier_name, contact, phone, address, status, remark,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE supplier_name = VALUES(supplier_name), contact = VALUES(contact),
                      phone = VALUES(phone), address = VALUES(address), status = 1, remark = VALUES(remark)
                    """, IdWorker.getId(), code, name, V55CoreService.str(body, "contact"),
                    V55CoreService.str(body, "phone"), V55CoreService.str(body, "address"),
                    remark, V55CoreService.operator(), V55CoreService.operator());
            case "CUSTOMER" -> core.update("""
                    INSERT INTO wms_customer
                      (id, customer_code, customer_name, contact, phone, address, status, remark,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE customer_name = VALUES(customer_name), contact = VALUES(contact),
                      phone = VALUES(phone), address = VALUES(address), status = 1, remark = VALUES(remark)
                    """, IdWorker.getId(), code, name, V55CoreService.str(body, "contact"),
                    V55CoreService.str(body, "phone"), V55CoreService.str(body, "address"),
                    remark, V55CoreService.operator(), V55CoreService.operator());
            case "CARRIER" -> core.update("""
                    INSERT INTO wms_carrier
                      (id, carrier_code, carrier_name, contact, phone, service_level, status, remark,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, NOW(), ?, NOW(), 0)
                    ON DUPLICATE KEY UPDATE carrier_name = VALUES(carrier_name), contact = VALUES(contact),
                      phone = VALUES(phone), service_level = VALUES(service_level), status = 1, remark = VALUES(remark)
                    """, IdWorker.getId(), code, name, V55CoreService.str(body, "contact"),
                    V55CoreService.str(body, "phone"), V55CoreService.str(body, "serviceLevel"),
                    remark, V55CoreService.operator(), V55CoreService.operator());
            default -> throw new BusinessException(BizCode.BIZ_FAIL, "不支持主数据类型：" + type);
        }
    }
}
