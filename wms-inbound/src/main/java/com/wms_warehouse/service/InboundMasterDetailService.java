package com.wms_warehouse.service;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.ref.RefNameResolver;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsInboundOrder;
import com.wms_warehouse.entity.WmsInboundOrderItem;
import com.wms_warehouse.vo.WmsInboundOrderItemVO;
import com.wms_warehouse.vo.WmsInboundOrderVO;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 入库单主从级联写（修复「单据信息主从支持级联新增/删除/更新同一事务」）。
 *
 * <p>主表与明细在同一本地事务内提交：任一明细校验失败则主表一并回滚；
 * 明细采用「按外键逻辑删除旧行 + 逐行插入」的全量替换口径，保证数据库与页面所见一致。
 */
@Service
public class InboundMasterDetailService {

    private static final Set<String> HEADER_FIELDS = Set.of(
            "order_no", "order_type", "warehouse_id", "owner_id", "supplier_id",
            "ref_no", "status", "expected_date", "operator_id", "remark");
    private static final Set<String> EDITABLE_STATUS = Set.of("CREATED", "DRAFT", "新建", "草稿");

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private RefNameResolver refNameResolver;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> saveWithChildren(Map<String, Object> body) {
        Map<String, Object> header = asMap(body.get("order"));
        if (header.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "入库单主表信息不能为空");
        }
        Object idObj = first(header, "id");
        Long id = toLong(idObj);
        Map<String, Object> current = id == null ? null : one("SELECT * FROM wms_inbound_order WHERE id = ? AND deleted = 0", id);
        if (id != null && current == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "入库单不存在：" + id);
        }
        if (current != null) {
            String status = str(current.get("status"));
            if (!EDITABLE_STATUS.contains(status)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许修改入库单主从数据：" + status);
            }
        }
        if (id == null) {
            id = insertHeader(header);
        } else {
            updateHeader(id, header);
        }

        Object itemsObj = body.get("items");
        int itemCount = 0;
        if (itemsObj instanceof List<?> list) {
            String status = current == null ? "CREATED" : str(current.get("status"));
            if (!EDITABLE_STATUS.contains(status)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许修改入库单明细：" + status);
            }
            jdbcTemplate.update("UPDATE wms_inbound_order_item SET deleted = 1 WHERE order_id = ? AND deleted = 0", id);
            int line = 1;
            Object ownerId = first(header, "ownerId", "owner_id");
            if (ownerId == null && current != null) {
                ownerId = current.get("owner_id");
            }
            for (Object row : list) {
                Map<String, Object> item = asMap(row);
                if (item.isEmpty()) {
                    continue;
                }
                insertItem(id, line++, item, ownerId);
                itemCount++;
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        // Map 返回值不走 LongIdJacksonConfig 的 Bean 属性保护，必须显式转字符串，避免 19 位雪花 ID 在前端 JS 丢精度
        result.put("id", String.valueOf(id));
        result.put("itemCount", itemCount);
        return result;
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteWithChildren(Long id) {
        jdbcTemplate.update("UPDATE wms_inbound_order_item SET deleted = 1 WHERE order_id = ? AND deleted = 0", id);
        jdbcTemplate.update("UPDATE wms_inbound_order SET deleted = 1 WHERE id = ? AND deleted = 0", id);
    }

    public Map<String, Object> withChildren(Long id) {
        Map<String, Object> header = one("SELECT * FROM wms_inbound_order WHERE id = ? AND deleted = 0", id);
        if (header == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "入库单不存在：" + id);
        }
        List<Map<String, Object>> itemRows = jdbcTemplate.queryForList(
                "SELECT * FROM wms_inbound_order_item WHERE order_id = ? AND deleted = 0 ORDER BY line_no, id", id);
        WmsInboundOrderVO hvo = new WmsInboundOrderVO();
        hvo.setId(toLong(header.get("id")));
        hvo.setOrderNo(str(header.get("order_no")));
        hvo.setOrderType(str(header.get("order_type")));
        hvo.setWarehouseId(toLong(header.get("warehouse_id")));
        hvo.setOwnerId(toLong(header.get("owner_id")));
        hvo.setSupplierId(toLong(header.get("supplier_id")));
        hvo.setRefNo(str(header.get("ref_no")));
        hvo.setStatus(str(header.get("status")));
        hvo.setExpectedDate(toDate(header.get("expected_date")));
        hvo.setOperatorId(toLong(header.get("operator_id")));
        hvo.setCreatedAt(toLdt(header.get("created_at")));
        hvo.setUpdatedAt(toLdt(header.get("updated_at")));
        hvo.setCreateTime(toLdt(header.get("create_time")));
        hvo.setUpdateTime(toLdt(header.get("update_time")));
        refNameResolver.fillWarehouses(List.of(hvo), WmsInboundOrderVO::getWarehouseId, WmsInboundOrderVO::setWarehouseName);
        refNameResolver.fillOwners(List.of(hvo), WmsInboundOrderVO::getOwnerId, WmsInboundOrderVO::setOwnerName);
        refNameResolver.fillSuppliers(List.of(hvo), WmsInboundOrderVO::getSupplierId, WmsInboundOrderVO::setSupplierName);

        List<WmsInboundOrderItemVO> ivos = new ArrayList<>();
        for (Map<String, Object> r : itemRows) {
            WmsInboundOrderItemVO vo = new WmsInboundOrderItemVO();
            vo.setId(toLong(r.get("id")));
            vo.setOrderId(toLong(r.get("order_id")));
            vo.setLineNo(toInt(r.get("line_no")));
            vo.setSkuId(toLong(r.get("sku_id")));
            vo.setBatchNo(str(r.get("batch_no")));
            vo.setExpectedQty(toDec(r.get("expected_qty")));
            vo.setReceivedQty(toDec(r.get("received_qty")));
            vo.setPutawayQty(toDec(r.get("putaway_qty")));
            vo.setLocationId(toLong(r.get("location_id")));
            vo.setStatus(str(r.get("status")));
            vo.setCreateTime(toLdt(r.get("create_time")));
            vo.setUpdateTime(toLdt(r.get("update_time")));
            ivos.add(vo);
        }
        refNameResolver.fillSkus(ivos, WmsInboundOrderItemVO::getSkuId, WmsInboundOrderItemVO::setSkuName);
        refNameResolver.fillLocations(ivos, WmsInboundOrderItemVO::getLocationId, WmsInboundOrderItemVO::setLocationCode);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("header", hvo);
        result.put("items", ivos);
        return result;
    }

    private Long insertHeader(Map<String, Object> header) {
        String orderNo = str(first(header, "orderNo", "order_no"));
        if (orderNo == null || orderNo.isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "入库单号不能为空");
        }
        if (toLong(first(header, "warehouseId", "warehouse_id")) == null
                || toLong(first(header, "ownerId", "owner_id")) == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仓库与货主不能为空");
        }
        List<String> cols = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (Map.Entry<String, Object> e : header.entrySet()) {
            String col = camelToSnake(e.getKey());
            if (!HEADER_FIELDS.contains(col) || e.getValue() == null || "id".equals(col)) {
                continue;
            }
            cols.add(col);
            args.add(e.getValue());
        }
        if (cols.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "入库单主表缺少可保存字段");
        }
        String sql = "INSERT INTO wms_inbound_order (" + String.join(", ", cols) + ") VALUES ("
                + String.join(", ", cols.stream().map(c -> "?").toList()) + ")";
        jdbcTemplate.update(sql, args.toArray());
        return jdbcTemplate.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private void updateHeader(Long id, Map<String, Object> header) {
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        for (Map.Entry<String, Object> e : header.entrySet()) {
            String col = camelToSnake(e.getKey());
            if (!HEADER_FIELDS.contains(col) || "id".equals(col) || e.getValue() == null) {
                continue;
            }
            sets.add(col + " = ?");
            args.add(e.getValue());
        }
        if (sets.isEmpty()) {
            return;
        }
        args.add(id);
        jdbcTemplate.update("UPDATE wms_inbound_order SET " + String.join(", ", sets) + " WHERE id = ?", args.toArray());
    }

    private void insertItem(Long orderId, int line, Map<String, Object> item, Object ownerId) {
        Long skuId = toLong(first(item, "skuId", "sku_id"));
        if (skuId == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "入库单明细第 " + line + " 行缺少 SKU");
        }
        BigDecimal qty = toDec(first(item, "expectedQty", "expected_qty"));
        if (qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.FIELD_READONLY, "入库单明细第 " + line + " 行预期数量必须大于 0");
        }
        jdbcTemplate.update(
                "INSERT INTO wms_inbound_order_item (order_id, line_no, sku_id, batch_no, expected_qty, "
                        + "received_qty, putaway_qty, location_id, status, owner_id) VALUES (?, ?, ?, ?, ?, 0, 0, ?, ?, ?)",
                orderId, line, skuId, str(first(item, "batchNo", "batch_no")), qty,
                toLong(first(item, "locationId", "location_id")),
                strOr(first(item, "status"), "PENDING"), toLong(ownerId));
    }

    private static Map<String, Object> asMap(Object o) {
        return o instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
    }

    private static Object first(Map<String, Object> m, String... keys) {
        for (String k : keys) {
            if (m.containsKey(k) && m.get(k) != null) {
                return m.get(k);
            }
        }
        return null;
    }

    private static Long toLong(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        return Long.valueOf(String.valueOf(o));
    }

    private static BigDecimal toDec(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        return new BigDecimal(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Integer toInt(Object o) {
        if (o == null || String.valueOf(o).isBlank()) return null;
        return Integer.valueOf(String.valueOf(o));
    }

    private static java.time.LocalDateTime toLdt(Object o) {
        if (o == null) return null;
        if (o instanceof java.time.LocalDateTime l) return l;
        if (o instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (o instanceof java.util.Date d) {
            return java.time.LocalDateTime.ofInstant(d.toInstant(), java.time.ZoneId.systemDefault());
        }
        return java.time.LocalDateTime.parse(String.valueOf(o).replace(' ', 'T'));
    }

    private static java.time.LocalDate toDate(Object o) {
        if (o == null) return null;
        if (o instanceof java.time.LocalDate d) return d;
        if (o instanceof java.sql.Date d) return d.toLocalDate();
        String s = String.valueOf(o);
        return s.isBlank() ? null : java.time.LocalDate.parse(s.substring(0, 10));
    }

    private static String strOr(Object o, String def) {
        String s = str(o);
        return s == null || s.isBlank() ? def : s;
    }

    private static String camelToSnake(String name) {
        return name.replaceAll("([A-Z])", "_$1").toLowerCase();
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }
}
