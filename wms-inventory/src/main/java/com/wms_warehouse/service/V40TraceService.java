package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.ref.RefNameResolver;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.util.CsvExport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V4.0 F-04：全链路批次与序列号追溯（正向 / 反向 / 召回清单 / SN 一物一码）。
 *
 * <p>链路一律从 {@code wms_inventory_txn} 流水与单据快照还原，即使上游单据被逻辑删除
 * 也标注「来源单据已删除」，不出现断链空白；口径与对账同源。
 */
@DS("master")
@Service
public class V40TraceService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private RefNameResolver refNameResolver;

    public Map<String, Object> forward(Map<String, Object> body) {
        Long ownerId = requireOwner(body.get("ownerId"));
        ownerScopeGuard.assertQueryAllowed(ownerId);
        String batchNo = str(body.get("batchNo"));
        if (batchNo == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "batchNo 不能为空");
        }
        Long skuId = body.get("skuId") == null ? null : Long.valueOf(String.valueOf(body.get("skuId")));
        List<Object> args = new ArrayList<>(List.of(ownerId, batchNo));
        String skuCond = "";
        if (skuId != null) {
            skuCond = " AND sku_id = ? ";
            args.add(skuId);
        }
        List<Map<String, Object>> txns = jdbcTemplate.queryForList("""
                SELECT txn_no, txn_type, warehouse_id, sku_id, location_id, batch_no,
                       qty_change, qty_before, qty_after, ref_order_no, created_at
                FROM wms_inventory.wms_inventory_txn
                WHERE deleted = 0 AND owner_id = ? AND batch_no = ? """ + skuCond + "\n" + """
                ORDER BY created_at ASC, id ASC
                """, args.toArray());

        List<Map<String, Object>> nodes = new ArrayList<>();
        Set<String> suppliers = new LinkedHashSet<>();
        Set<String> customers = new LinkedHashSet<>();
        boolean deletedSource = false;
        for (Map<String, Object> t : txns) {
            Map<String, Object> n = new LinkedHashMap<>();
            String ref = str(t.get("ref_order_no"));
            n.put("txnNo", t.get("txn_no"));
            n.put("txnType", t.get("txn_type"));
            n.put("warehouseId", String.valueOf(t.get("warehouse_id")));
            n.put("skuId", String.valueOf(t.get("sku_id")));
            n.put("locationId", String.valueOf(t.get("location_id")));
            n.put("batchNo", t.get("batch_no"));
            n.put("qtyChange", t.get("qty_change"));
            n.put("qtyAfter", t.get("qty_after"));
            n.put("refOrderNo", ref == null ? "" : ref);
            n.put("createdAt", String.valueOf(t.get("created_at")));

            String docType = "UNKNOWN", docNo = ref == null ? "" : ref, docStatus = "";
            String supplierId = "", customerId = "", trackingNo = "";
            if (ref != null && !ref.isBlank()) {
                List<Map<String, Object>> in = jdbcTemplate.queryForList(
                        "SELECT order_no, supplier_id, status, deleted FROM wms_inbound_order WHERE order_no=? LIMIT 1", ref);
                List<Map<String, Object>> out = jdbcTemplate.queryForList(
                        "SELECT order_no, customer_id, tracking_no, status, deleted FROM wms_outbound_order WHERE order_no=? LIMIT 1", ref);
                if (!in.isEmpty()) {
                    Map<String, Object> d = in.get(0);
                    docType = "INBOUND";
                    docStatus = String.valueOf(d.get("status"));
                    supplierId = String.valueOf(d.get("supplier_id"));
                    if ("1".equals(String.valueOf(d.get("deleted")))) {
                        docStatus = "来源单据已删除";
                        deletedSource = true;
                    } else {
                        suppliers.add(docNo + "(供应商 " + supplierId + ")");
                    }
                } else if (!out.isEmpty()) {
                    Map<String, Object> d = out.get(0);
                    docType = "OUTBOUND";
                    docStatus = String.valueOf(d.get("status"));
                    customerId = String.valueOf(d.get("customer_id"));
                    trackingNo = d.get("tracking_no") == null ? "" : String.valueOf(d.get("tracking_no"));
                    if ("1".equals(String.valueOf(d.get("deleted")))) {
                        docStatus = "来源单据已删除";
                        deletedSource = true;
                    } else {
                        customers.add(docNo + "(客户 " + customerId + (trackingNo.isBlank() ? "" : " / 运单 " + trackingNo) + ")");
                    }
                }
            }
            n.put("docType", docType);
            n.put("docNo", docNo);
            n.put("docStatus", docStatus);
            n.put("supplierId", supplierId);
            n.put("customerId", customerId);
            n.put("trackingNo", trackingNo);
            nodes.add(n);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", "wms_inventory_txn 流水 + 单据快照（与对账同源）");
        out.put("ownerId", String.valueOf(ownerId));
        out.put("batchNo", batchNo);
        out.put("nodes", nodes);
        out.put("suppliers", suppliers);
        out.put("customers", customers);
        out.put("deletedSource", deletedSource);
        out.put("brokenChain", false);
        return out;
    }

    /** 反向：出库单/运单 → 领用批次 → 上游入库单与供应商 */
    public Map<String, Object> backward(Map<String, Object> body) {
        Long ownerId = requireOwner(body.get("ownerId"));
        ownerScopeGuard.assertQueryAllowed(ownerId);
        String orderNo = str(body.get("outboundOrderNo"));
        String batchNo = str(body.get("batchNo"));
        List<Object> args = new ArrayList<>(List.of(ownerId));
        String cond = " WHERE deleted = 0 AND owner_id = ? ";
        if (orderNo != null) {
            cond += " AND ref_order_no = ? ";
            args.add(orderNo);
        }
        if (batchNo != null) {
            cond += " AND batch_no = ? ";
            args.add(batchNo);
        }
        cond += " AND txn_type IN ('PICK','SHIP','OUTBOUND','ADJUST') ";
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT batch_no, ref_order_no, sku_id, location_id FROM wms_inventory.wms_inventory_txn "
                        + cond + " ORDER BY batch_no", args.toArray());
        List<Map<String, Object>> batches = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            String b = String.valueOf(r.get("batch_no"));
            Map<String, Object> fwd = forward(Map.of("ownerId", ownerId, "batchNo", b,
                    "skuId", String.valueOf(r.get("sku_id"))));
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("batchNo", b);
            item.put("outboundOrderNo", r.get("ref_order_no"));
            item.put("skuId", String.valueOf(r.get("sku_id")));
            item.put("locationId", String.valueOf(r.get("location_id")));
            item.put("suppliers", fwd.get("suppliers"));
            item.put("upstreamNodes", ((List<?>) fwd.get("nodes")).stream()
                    .filter(n -> "INBOUND".equals(((Map<?, ?>) n).get("docType")))
                    .toList());
            batches.add(item);
        }
        return Map.of("caliber", "出库流水反查领用批次，再按流水还原上游入库与供应商",
                "ownerId", String.valueOf(ownerId), "outboundOrderNo", orderNo == null ? "" : orderNo,
                "materialBatches", batches, "brokenChain", false);
    }

    public ResponseEntity<byte[]> recallExport(Map<String, Object> body) {
        Map<String, Object> trace = forward(body);
        List<Map<String, Object>> nodes = (List<Map<String, Object>>) trace.get("nodes");
        return CsvExport.response("wms-v4-recall-" + body.get("batchNo") + ".csv",
                List.of("货主ID", "批次号", "流水号", "类型", "单据类型", "单据号", "单据状态",
                        "库位ID", "数量变化", "变动后", "供应商", "客户", "运单号", "时间"),
                List.of("ownerId", "batchNo", "txnNo", "txnType", "docType", "docNo", "docStatus",
                        "locationId", "qtyChange", "qtyAfter", "supplierId", "customerId", "trackingNo", "createdAt"),
                nodes);
    }

    public Map<String, Object> registerSn(Map<String, Object> body) {
        Long ownerId = requireOwner(body.get("ownerId"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        String sn = str(body.get("snCode"));
        if (sn == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "snCode 不能为空");
        }
        Long skuId = body.get("skuId") == null ? null : Long.valueOf(String.valueOf(body.get("skuId")));
        Long warehouseId = body.get("warehouseId") == null ? null : Long.valueOf(String.valueOf(body.get("warehouseId")));
        if (skuId == null || warehouseId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "skuId 与 warehouseId 不能为空");
        }
        try {
            jdbcTemplate.update("""
                    INSERT INTO wms_sn_registry
                        (sn_code, owner_id, sku_id, warehouse_id, location_id, batch_no, status, doc_no, create_by)
                    VALUES (?, ?, ?, ?, ?, ?, 'IN_STOCK', ?, ?)
                    """, sn, ownerId, skuId, warehouseId,
                    body.get("locationId") == null ? null : Long.valueOf(String.valueOf(body.get("locationId"))),
                    str(body.get("batchNo")) == null ? "" : str(body.get("batchNo")),
                    str(body.get("docNo")), UserContext.getUsername() == null ? "system" : UserContext.getUsername());
        } catch (DuplicateKeyException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "序列号已存在：" + sn);
        }
        return Map.of("snCode", sn, "status", "IN_STOCK", "ownerId", String.valueOf(ownerId), "duplicated", false);
    }

    public Map<String, Object> snPage(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        java.util.Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed != null) {
            if (allowed.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND owner_id IN (").append(String.join(",", java.util.Collections.nCopies(allowed.size(), "?"))).append(") ");
                args.addAll(allowed);
            }
        } else if (body.get("ownerId") != null) {
            ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(body.get("ownerId"))));
            where.append(" AND owner_id = ? ");
            args.add(Long.valueOf(String.valueOf(body.get("ownerId"))));
        }
        if (str(body.get("status")) != null) {
            where.append(" AND status = ? ");
            args.add(str(body.get("status")));
        }
        Integer total = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_sn_registry " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, sn_code, owner_id, sku_id, warehouse_id, location_id, batch_no, status, doc_no, create_time
                FROM wms_sn_registry """ + where + " ORDER BY id DESC LIMIT ?, ?", pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            r.put("id", String.valueOf(r.get("id")));
            r.put("ownerId", String.valueOf(r.get("owner_id")));
            r.put("skuId", String.valueOf(r.get("sku_id")));
            r.put("warehouseId", String.valueOf(r.get("warehouse_id")));
            r.put("locationId", r.get("location_id") == null ? null : String.valueOf(r.get("location_id")));
            // 前端列名与 registerSn 返回值统一使用驼峰，原蛇形字段保留兼容对账/导出
            r.put("snCode", r.get("sn_code"));
            r.put("batchNo", r.get("batch_no"));
            r.put("docNo", r.get("doc_no"));
            r.put("statusLabel", switch (String.valueOf(r.get("status"))) {
                case "IN_STOCK" -> "在库";
                case "SHIPPED" -> "已出库";
                case "VOID" -> "已作废";
                default -> String.valueOf(r.get("status"));
            });
        }
        refNameResolver.fillOwners(rows, r -> asLong(r.get("ownerId")), (r, n) -> r.put("ownerName", n));
        refNameResolver.fillSkus(rows, r -> asLong(r.get("skuId")), (r, n) -> r.put("skuName", n));
        refNameResolver.fillWarehouses(rows, r -> asLong(r.get("warehouseId")), (r, n) -> r.put("warehouseName", n));
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", rows);
    }

    public Map<String, Object> snDetail(String snCode) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_sn_registry WHERE sn_code=? AND deleted=0", snCode);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "序列号不存在：" + snCode);
        }
        ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(rows.get(0).get("owner_id"))));
        Map<String, Object> r = rows.get(0);
        r.put("id", String.valueOf(r.get("id")));
        r.put("ownerId", String.valueOf(r.get("owner_id")));
        r.put("skuId", String.valueOf(r.get("sku_id")));
        r.put("warehouseId", String.valueOf(r.get("warehouse_id")));
        return r;
    }

    private static Long requireOwner(Object o) {
        if (o == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId 不能为空");
        }
        return Long.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private static Long asLong(Object v) {
        if (v == null) return null;
        try { return Long.valueOf(String.valueOf(v).trim()); } catch (NumberFormatException e) { return null; }
    }
}
