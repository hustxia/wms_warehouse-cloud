package com.wms_warehouse.adapter;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsInventory;
import com.wms_warehouse.service.V55CoreService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * M4-4 退货出库适配层：退供应商（SUPPLIER）/ 退回客户（CUSTOMER）两类单据。
 * 与 V5.1 换货出库（wms_return_disposal EXCHANGE）并列，不复用 V5.1 处置表。
 * 审批后经 InventoryCoreService 扣库存并写 RETURN_SUPPLIER_OUT / RETURN_CUSTOMER_OUT 流水。
 */
@Component
public class V55ReturnOutAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-RETURN";
    private static final List<String> DOC_TYPES = List.of("RETURN_OUT_SUP", "RETURN_OUT_CUST");
    private static final String TXN_SUPPLIER = "RETURN_SUPPLIER_OUT";
    private static final String TXN_CUSTOMER = "RETURN_CUSTOMER_OUT";

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "退货出库"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if ("RETURN_OUT_SUP".equals(docType)) return create(body, "SUPPLIER", "RETURN_OUT_SUP", TXN_SUPPLIER);
        if ("RETURN_OUT_CUST".equals(docType)) return create(body, "CUSTOMER", "RETURN_OUT_CUST", TXN_CUSTOMER);
        throw new BusinessException(BizCode.BIZ_FAIL, "退货出库适配器不支持单据类型：" + docType);
    }

    /** 按 returnType 建退货出库单 + 集成单 + V3.3 映射 */
    public Map<String, Object> create(Map<String, Object> body) {
        String type = V55CoreService.str(body, "returnType");
        if ("SUPPLIER".equals(type)) return create(body, "SUPPLIER", "RETURN_OUT_SUP", TXN_SUPPLIER);
        if ("CUSTOMER".equals(type)) return create(body, "CUSTOMER", "RETURN_OUT_CUST", TXN_CUSTOMER);
        throw new BusinessException(BizCode.BIZ_FAIL, "returnType 必须为 SUPPLIER/CUSTOMER");
    }

    private Map<String, Object> create(Map<String, Object> body, String returnType,
                                       String docType, String txnType) {
        String partnerCode = V55CoreService.str(body, "partnerCode");
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        Long ownerId = V55CoreService.lng(body, "ownerId");
        Long skuId = V55CoreService.lng(body, "skuId");
        Long locationId = V55CoreService.lng(body, "locationId");
        BigDecimal qty = V55CoreService.dec(body, "qty");
        if (warehouseId == null || ownerId == null || skuId == null || locationId == null
                || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "退货出库要求 warehouseId/ownerId/skuId/locationId/qty(>0)");
        }
        if ("SUPPLIER".equals(returnType)) core.requireSupplier(partnerCode);
        else core.requireCustomer(partnerCode);
        core.guardScope(warehouseId, ownerId, true);
        core.requireSku(skuId);
        core.requireLocationInWarehouse(locationId, warehouseId);
        String batchNo = V55CoreService.str(body, "batchNo") == null ? "" : V55CoreService.str(body, "batchNo");
        String sourceOrderNo = V55CoreService.str(body, "sourceOrderNo");
        String extOrderNo = V55CoreService.str(body, "extOrderNo");
        return core.acceptDoc(APP_CODE, docType, "V55-RO", extOrderNo,
                V55CoreService.str(body, "requestId"), body, (docId, docNo) -> {
                    long returnId = IdWorker.getId();
                    String returnNo = V55CoreService.nextNo("RO");
                    core.update("""
                            INSERT INTO wms_v55_return_out_order
                              (id, return_no, doc_id, return_type, status, source_order_no, partner_code,
                               ext_order_no, warehouse_id, owner_id, sku_id, batch_no, location_id,
                               qty, txn_type, remark, request_id, create_by, create_time, update_by, update_time, deleted)
                            VALUES (?, ?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                            """, returnId, returnNo, docId, returnType, sourceOrderNo, partnerCode, extOrderNo,
                            warehouseId, ownerId, skuId, batchNo, locationId, qty, txnType,
                            V55CoreService.str(body, "remark"), V55CoreService.requireRequestId(
                                    V55CoreService.str(body, "requestId")),
                            V55CoreService.operator(), V55CoreService.operator());
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("returnId", String.valueOf(returnId));
                    r.put("returnNo", returnNo);
                    r.put("returnType", returnType);
                    r.put("txnType", txnType);
                    r.put("status", "CREATED");
                    r.put("partnerCode", partnerCode);
                    r.put("extStatus", "CREATED");
                    return r;
                });
    }

    /** CREATED → APPROVED（条件 UPDATE 影响行数 = 1） */
    public Map<String, Object> approve(Map<String, Object> body) {
        String returnNo = V55CoreService.str(body, "returnNo");
        if (returnNo == null) throw new BusinessException(BizCode.BIZ_FAIL, "returnNo 必填");
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_RO_APPROVE", () -> {
            Map<String, Object> order = requireReturn(returnNo);
            core.guardScope(V55CoreService.toLong(order.get("warehouse_id")),
                    V55CoreService.toLong(order.get("owner_id")), true);
            core.transition("wms_v55_return_out_order", V55CoreService.toLong(order.get("id")), "CREATED", "APPROVED");
            return Map.of("returnNo", returnNo, "status", "APPROVED");
        });
    }

    /** APPROVED → DONE + InventoryCoreService 扣减库存与流水；异常补偿回 APPROVED */
    public Map<String, Object> execute(Map<String, Object> body) {
        String returnNo = V55CoreService.str(body, "returnNo");
        if (returnNo == null) throw new BusinessException(BizCode.BIZ_FAIL, "returnNo 必填");
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_RO_EXECUTE", () -> {
            Map<String, Object> order = requireReturn(returnNo);
            core.guardScope(V55CoreService.toLong(order.get("warehouse_id")),
                    V55CoreService.toLong(order.get("owner_id")), true);
            Long id = V55CoreService.toLong(order.get("id"));
            String txnType = String.valueOf(order.get("txn_type"));
            core.transition("wms_v55_return_out_order", id, "APPROVED", "DONE");
            try {
                WmsInventory inv = core.requireOwnedInventory(
                        V55CoreService.toLong(order.get("warehouse_id")),
                        V55CoreService.toLong(order.get("owner_id")),
                        V55CoreService.toLong(order.get("sku_id")),
                        V55CoreService.toLong(order.get("location_id")),
                        String.valueOf(order.get("batch_no") == null ? "" : order.get("batch_no")));
                BigDecimal qty = V55CoreService.toDec(order.get("qty"));
                core.inventoryCoreService.decreaseOnHand(inv.getId(), qty, txnType, returnNo,
                        "V5.5 退货出库：" + order.get("return_type"));
                core.update("UPDATE wms_v55_return_out_order SET inventory_id = ?, update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND deleted = 0", inv.getId(), V55CoreService.operator(), id);
                if (order.get("doc_id") != null) {
                    core.update("UPDATE wms_v55_integration_doc SET status = 'DONE', ext_status = 'DONE', "
                            + "update_by = ?, update_time = NOW() WHERE id = ? AND deleted = 0",
                            V55CoreService.operator(), order.get("doc_id"));
                    core.update("UPDATE wms_open_order_map SET ext_status = 'DONE', update_by = ?, update_time = NOW() "
                            + "WHERE wms_doc_id = ? AND deleted = 0",
                            V55CoreService.operator(), order.get("doc_id"));
                    core.enqueueCallback(APP_CODE, String.valueOf(order.get("ext_order_no")),
                            String.valueOf(order.get("return_type")).equals("SUPPLIER") ? "RETURN_OUT_SUP" : "RETURN_OUT_CUST",
                            V55CoreService.toLong(order.get("doc_id")), returnNo, "SHIPPED",
                            Map.of("returnNo", returnNo, "qty", V55CoreService.plain(qty)));
                }
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("returnNo", returnNo);
                r.put("status", "DONE");
                r.put("inventoryId", String.valueOf(inv.getId()));
                r.put("qty", V55CoreService.plain(qty));
                r.put("txnType", txnType);
                return r;
            } catch (RuntimeException e) {
                core.update("UPDATE wms_v55_return_out_order SET status = 'APPROVED', update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND status = 'DONE' AND deleted = 0", V55CoreService.operator(), id);
                throw e;
            }
        });
    }

    /** CREATED / APPROVED → CANCELLED（不动库存） */
    public Map<String, Object> cancel(Map<String, Object> body) {
        String returnNo = V55CoreService.str(body, "returnNo");
        if (returnNo == null) throw new BusinessException(BizCode.BIZ_FAIL, "returnNo 必填");
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_RO_CANCEL", () -> {
            Map<String, Object> order = requireReturn(returnNo);
            core.guardScope(V55CoreService.toLong(order.get("warehouse_id")),
                    V55CoreService.toLong(order.get("owner_id")), true);
            if (core.update("UPDATE wms_v55_return_out_order SET status = 'CANCELLED', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND status IN ('CREATED','APPROVED') AND deleted = 0",
                    V55CoreService.operator(), order.get("id")) != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + order.get("status"));
            }
            return Map.of("returnNo", returnNo, "status", "CANCELLED");
        });
    }

    public Map<String, Object> page(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        core.appendText(where, args, "return_no", V55CoreService.str(body, "returnNo"), false);
        core.appendText(where, args, "return_type", V55CoreService.str(body, "returnType"), false);
        core.appendText(where, args, "status", V55CoreService.str(body, "status"), false);
        core.appendText(where, args, "partner_code", V55CoreService.str(body, "partnerCode"), false);
        Long warehouseId = V55CoreService.lng(body, "warehouseId");
        if (warehouseId != null) {
            core.warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            core.appendWarehouseScope(where, args, "warehouse_id");
        }
        core.appendOwnerScope(where, args, "owner_id", V55CoreService.lng(body, "ownerId"), true);
        int total = core.count("SELECT COUNT(*) FROM wms_v55_return_out_order" + where, args.toArray());
        int pn = V55CoreService.pageNum(body), ps = V55CoreService.pageSize(body);
        List<Map<String, Object>> records = core.rows("SELECT * FROM wms_v55_return_out_order" + where
                + " ORDER BY create_time DESC LIMIT ? OFFSET ?", core.concat(args, ps, (pn - 1) * ps));
        return core.pageResult(total, pn, ps, records);
    }

    /** 退货出库详情（含关联集成单与库存流水，按 returnNo） */
    public Map<String, Object> detail(String returnNo) {
        Map<String, Object> order = requireReturn(returnNo);
        core.guardScope(V55CoreService.toLong(order.get("warehouse_id")),
                V55CoreService.toLong(order.get("owner_id")), false);
        Map<String, Object> out = core.oneCamel("SELECT * FROM wms_v55_return_out_order "
                + "WHERE return_no = ? AND deleted = 0", returnNo);
        if (order.get("doc_id") != null) {
            out.put("integrationDoc", core.one("SELECT * FROM wms_v55_integration_doc "
                    + "WHERE id = ? AND deleted = 0", order.get("doc_id")));
        }
        out.put("txns", core.rows("SELECT * FROM wms_inventory.wms_inventory_txn "
                + "WHERE ref_order_no = ? ORDER BY id", returnNo));
        return out;
    }

    private Map<String, Object> requireReturn(String returnNo) {
        Map<String, Object> order = core.one("SELECT * FROM wms_v55_return_out_order "
                + "WHERE return_no = ? AND deleted = 0", returnNo);
        if (order == null) throw new BusinessException(BizCode.NOT_FOUND, "退货出库单不存在：" + returnNo);
        return order;
    }
}
