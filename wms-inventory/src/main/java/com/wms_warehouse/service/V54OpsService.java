package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsInventory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V5.4 增值服务与组合加工：增值工单（贴标/换标/组套/拆套/包装/称重/加工）、越库与直通、
 * 寄售 / VMI 隔离台账、生产入出库与 MES 领退料。
 *
 * <p>数据源约定（同 V5.2/V5.3）：本服务**不加 @DS、不加 @Transactional**——新表在主库 wms_warehouse；
 * 一切库存写入经 {@link InventoryCoreService} 的 @DS("inv") 独立事务；
 * 读库存显式 {@code wms_inventory.wms_inventory} schema；失败时补偿主库占位状态。
 */
@Service
public class V54OpsService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final List<String> VAS_TYPES = List.of("LABEL", "RELABEL", "PACK", "WEIGH", "PROCESS", "KIT", "UNPACK");
    private static final List<String> CHARGE_BASIS = List.of("PIECE", "HOUR", "WEIGHT");
    private static final List<String> TASK_MODES = List.of("CROSS_DOCK", "FLOW_THROUGH");
    private static final String CONSIGNMENT = "CONSIGNMENT";
    private static final long CROSS_DOCK_VIRTUAL_LOCATION = 0L;

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private InventoryCoreService inventoryCoreService;
    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== meta ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("vasTypes", VAS_TYPES);
        enums.put("vasStatuses", List.of("CREATED", "IN_PROGRESS", "DONE", "CANCELLED"));
        enums.put("chargeBasis", CHARGE_BASIS);
        enums.put("taskModes", TASK_MODES);
        enums.put("taskStatuses", List.of("CREATED", "DONE", "CANCELLED"));
        enums.put("consignmentTxnTypes", List.of("CONSIGN_IN", "CONSIGN_OUT"));
        enums.put("mesActions", List.of("ISSUE", "RETURN"));
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) {
            owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        }
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) {
            warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        }
        out.put("warehouses", warehouses);
        out.put("skus", rows("SELECT id, sku_code, sku_name, weight FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("locations", rows("SELECT id, location_code, warehouse_id FROM wms_location WHERE deleted = 0 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        return out;
    }

    // ==================== F-01 ~ F-04 增值工单与组套拆套 ====================

    public Map<String, Object> vasCreate(Map<String, Object> body) {
        String type = str(body, "orderType");
        String chargeBasis = str(body, "chargeBasis");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        Long locationId = lng(body, "locationId");
        BigDecimal planQty = dec(body, "planQty");
        BigDecimal unitPrice = dec(body, "unitPrice");
        if (!VAS_TYPES.contains(type)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "orderType 必须为 " + VAS_TYPES);
        }
        if (!CHARGE_BASIS.contains(chargeBasis)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "chargeBasis 必须为 " + CHARGE_BASIS);
        }
        if (warehouseId == null || ownerId == null || skuId == null || locationId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId/locationId 必填");
        }
        if (planQty == null || planQty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "planQty 必须大于 0");
        }
        if (unitPrice == null || unitPrice.signum() < 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "unitPrice 不能为负");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        requireLocationInWarehouse(locationId, warehouseId, "作业库位");
        requireSku(skuId);

        String labelTemplate = str(body, "labelTemplateCode");
        if (("LABEL".equals(type) || "RELABEL".equals(type)) && !StringUtils.hasText(labelTemplate)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "贴标/换标工单必须填写 labelTemplateCode");
        }
        Long kitSkuId = lng(body, "kitSkuId");
        Long kitLocationId = lng(body, "kitLocationId");
        BigDecimal kitRatio = dec(body, "kitRatio");
        String kitBatchNo = str(body, "kitBatchNo");
        if ("KIT".equals(type) || "UNPACK".equals(type)) {
            if (kitSkuId == null || kitLocationId == null || kitRatio == null || kitRatio.signum() <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "组套/拆套必须填写 kitSkuId/kitLocationId/kitRatio(>0)");
            }
            requireSku(kitSkuId);
            requireLocationInWarehouse(kitLocationId, warehouseId, "配套库位");
        }
        BigDecimal continuedUnitPrice = dec(body, "continuedUnitPrice");
        BigDecimal firstWeight = dec(body, "firstWeight");
        if ("WEIGHT".equals(type) || "WEIGHT".equals(chargeBasis)) {
            if (continuedUnitPrice == null || continuedUnitPrice.signum() < 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "WEIGHT 口径必须填写 continuedUnitPrice");
            }
            if (firstWeight == null || firstWeight.signum() < 0) firstWeight = BigDecimal.ONE;
        }
        String batchNo = str(body, "batchNo") == null ? "" : str(body, "batchNo");
        String refOrderNo = str(body, "refOrderNo");
        String remark = str(body, "remark");
        BigDecimal laborHours = dec(body, "laborHours");
        BigDecimal grossWeight = dec(body, "grossWeight");
        List<?> materials = body.get("materials") instanceof List<?> l ? l : List.of();
        for (Object o : materials) {
            if (!(o instanceof Map<?, ?> mm)) throw new BusinessException(BizCode.BIZ_FAIL, "materials 明细格式错误");
            Map<String, Object> m = new LinkedHashMap<>();
            mm.forEach((k, v) -> m.put(String.valueOf(k), v));
            if (lng(m, "skuId") == null || lng(m, "locationId") == null
                    || dec(m, "usedQty") == null || dec(m, "usedQty").signum() <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "耗料明细要求 skuId/locationId/usedQty(>0)");
            }
            requireLocationInWarehouse(lng(m, "locationId"), warehouseId, "耗料库位");
            requireSku(lng(m, "skuId"));
        }

        String reqId = str(body, "requestId");
        final BigDecimal firstWeightValue = firstWeight == null ? BigDecimal.ONE : firstWeight;
        return idempotent(reqId, "VAS_CREATE", () -> {
            long id = IdWorker.getId();
            String orderNo = nextNo("VAS");
            jdbcTemplate.update("""
                    INSERT INTO wms_vas_work_order
                      (id, order_no, order_type, status, warehouse_id, owner_id, sku_id, batch_no, location_id,
                       plan_qty, done_qty, kit_sku_id, kit_batch_no, kit_ratio, kit_location_id, label_template_code,
                       charge_basis, unit_price, labor_hours, gross_weight, first_weight, continued_unit_price,
                       ref_order_no, remark, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, orderNo, type, warehouseId, ownerId, skuId, batchNo, locationId, planQty,
                    kitSkuId, kitBatchNo == null ? null : kitBatchNo, kitRatio, kitLocationId, labelTemplate,
                    chargeBasis, unitPrice, laborHours, grossWeight,
                    firstWeightValue, continuedUnitPrice,
                    refOrderNo, remark, trimToNull(reqId), operator(), operator());
            for (Object o : materials) {
                Map<String, Object> m = new LinkedHashMap<>();
                ((Map<?, ?>) o).forEach((k, v) -> m.put(String.valueOf(k), v));
                jdbcTemplate.update("""
                        INSERT INTO wms_vas_material
                          (id, work_order_no, sku_id, batch_no, location_id, used_qty, unit_name, remark,
                           create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                        """, IdWorker.getId(), orderNo, lng(m, "skuId"), str(m, "batchNo") == null ? "" : str(m, "batchNo"),
                        lng(m, "locationId"), dec(m, "usedQty"), str(m, "unitName"), str(m, "remark"), operator(), operator());
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("orderNo", orderNo);
            r.put("status", "CREATED");
            r.put("orderType", type);
            r.put("chargeBasis", chargeBasis);
            r.put("planQty", plain(planQty));
            r.put("materialCount", materials.size());
            return r;
        });
    }

    public Map<String, Object> vasStart(Map<String, Object> body) {
        String orderNo = str(body, "orderNo");
        if (!StringUtils.hasText(orderNo)) throw new BusinessException(BizCode.BIZ_FAIL, "orderNo 必填");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "VAS_START", () -> {
            Map<String, Object> order = requireVas(orderNo);
            guardVasOrder(order);
            transition("wms_vas_work_order", toLong(order.get("id")), "CREATED", "IN_PROGRESS", null);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("orderNo", orderNo);
            r.put("status", "IN_PROGRESS");
            return r;
        });
    }

    public Map<String, Object> vasFinish(Map<String, Object> body) {
        String orderNo = str(body, "orderNo");
        if (!StringUtils.hasText(orderNo)) throw new BusinessException(BizCode.BIZ_FAIL, "orderNo 必填");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "VAS_FINISH", () -> {
            Map<String, Object> order = requireVas(orderNo);
            guardVasOrder(order);
            Long id = toLong(order.get("id"));
            BigDecimal planQty = toDec(order.get("plan_qty"));
            BigDecimal actualQty = dec(body, "actualQty") == null ? planQty : dec(body, "actualQty");
            if (actualQty == null || actualQty.signum() <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "actualQty 必须大于 0");
            }
            // 条件 UPDATE 占位到 DONE，库存异常时补偿回 IN_PROGRESS 使可重试
            if (update("UPDATE wms_vas_work_order SET status = 'DONE', done_qty = ?, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0 AND status = 'IN_PROGRESS'", actualQty, operator(), id) != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅进行中的增值工单可完工：" + order.get("status"));
            }
            try {
                int txnCount = applyVasInventory(order, actualQty);
                BigDecimal amount = writeCharge(order, actualQty, dec(body, "grossWeight"), dec(body, "laborHours"));
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("orderNo", orderNo);
                r.put("status", "DONE");
                r.put("doneQty", plain(actualQty));
                r.put("chargeAmount", amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
                r.put("txnCount", txnCount);
                return r;
            } catch (RuntimeException e) {
                update("UPDATE wms_vas_work_order SET status = 'IN_PROGRESS', done_qty = 0, update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND deleted = 0 AND status = 'DONE'", operator(), id);
                throw e;
            }
        });
    }

    public Map<String, Object> vasCancel(Map<String, Object> body) {
        String orderNo = str(body, "orderNo");
        if (!StringUtils.hasText(orderNo)) throw new BusinessException(BizCode.BIZ_FAIL, "orderNo 必填");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "VAS_CANCEL", () -> {
            Map<String, Object> order = requireVas(orderNo);
            guardVasOrder(order);
            int n = update("UPDATE wms_vas_work_order SET status = 'CANCELLED', update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0 AND status IN ('CREATED','IN_PROGRESS')", operator(), toLong(order.get("id")));
            if (n != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + order.get("status"));
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("orderNo", orderNo);
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> vasPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "order_no", str(body, "orderNo"), false);
        appendText(where, args, "order_type", str(body, "orderType"), false);
        appendText(where, args, "status", str(body, "status"), false);
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            appendWarehouseScope(where, args, "warehouse_id");
        }
        appendOwnerScope(where, args, "owner_id", ownerId, true);
        int total = count("SELECT COUNT(*) FROM wms_vas_work_order" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_vas_work_order" + where
                + " ORDER BY create_time DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    public Map<String, Object> vasDetail(String orderNo) {
        Map<String, Object> order = requireVas(orderNo);
        guardVasOrder(order);
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> camelOrder = new LinkedHashMap<>();
        order.forEach((k, v) -> camelOrder.put(camel(k), v));
        out.put("order", camelOrder);
        out.put("items", rows("SELECT * FROM wms_vas_material WHERE work_order_no = ? AND deleted = 0 ORDER BY id", orderNo));
        // wms_vas_charge 只追加：无 deleted 列
        out.put("charges", rows("SELECT * FROM wms_vas_charge WHERE work_order_no = ? ORDER BY id", orderNo));
        return out;
    }

    public Map<String, Object> vasChargePage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 "); // 只追加表：无 deleted 列
        List<Object> args = new ArrayList<>();
        appendText(where, args, "work_order_no", str(body, "workOrderNo"), false);
        appendOwnerScope(where, args, "owner_id", lng(body, "ownerId"), true);
        int total = count("SELECT COUNT(*) FROM wms_vas_charge" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_vas_charge" + where
                + " ORDER BY operated_at DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    /** 增值工单的耗料与组套/拆套库存动作，返回写入流水条数 */
    private int applyVasInventory(Map<String, Object> order, BigDecimal actualQty) {
        long wh = toLong(order.get("warehouse_id"));
        long owner = toLong(order.get("owner_id"));
        String orderNo = String.valueOf(order.get("order_no"));
        String type = String.valueOf(order.get("order_type"));
        int txn = 0;

        // 1) 通用耗料明细
        for (Map<String, Object> m : rows("SELECT * FROM wms_vas_material WHERE work_order_no = ? AND deleted = 0 ORDER BY id", orderNo)) {
            // rows() 返回 camelCase 键：skuId / locationId / batchNo / usedQty
            WmsInventory inv = requireOwnedInventory(wh, owner, toLong(m.get("skuId")),
                    toLong(m.get("locationId")), strOrEmpty(m.get("batchNo")), "耗料库存");
            inventoryCoreService.decreaseOnHand(inv.getId(), toDec(m.get("usedQty")), "VAS_MATERIAL_OUT", orderNo, "增值耗料");
            txn++;
        }

        // 2) 组套/拆套：一减一增，各一条流水
        if ("KIT".equals(type)) {
            BigDecimal kitQty = actualQty.multiply(toDec(order.get("kit_ratio")));
            WmsInventory from = requireOwnedInventory(wh, owner, toLong(order.get("kit_sku_id")),
                    toLong(order.get("kit_location_id")), strOrEmpty(order.get("kit_batch_no")), "组套原料库存");
            inventoryCoreService.decreaseOnHand(from.getId(), kitQty, "KIT_OUT", orderNo, "组套耗原料");
            inventoryCoreService.increaseOnHand(new InventoryKey(wh, owner, toLong(order.get("sku_id")),
                    toLong(order.get("location_id")), String.valueOf(order.get("batch_no") == null ? "" : order.get("batch_no")),
                    null, null, "OWNED"), actualQty, "KIT_IN", orderNo, "组套完工成品入库");
            txn += 2;
        } else if ("UNPACK".equals(type)) {
            WmsInventory from = requireOwnedInventory(wh, owner, toLong(order.get("sku_id")),
                    toLong(order.get("location_id")), String.valueOf(order.get("batch_no") == null ? "" : order.get("batch_no")), "拆套成品库存");
            inventoryCoreService.decreaseOnHand(from.getId(), actualQty, "UNPACK_OUT", orderNo, "拆套扣成品");
            BigDecimal partQty = actualQty.multiply(toDec(order.get("kit_ratio")));
            inventoryCoreService.increaseOnHand(new InventoryKey(wh, owner, toLong(order.get("kit_sku_id")),
                    toLong(order.get("kit_location_id")), strOrEmpty(order.get("kit_batch_no")),
                    null, null, "OWNED"), partQty, "UNPACK_IN", orderNo, "拆套拆出原料入库");
            txn += 2;
        }
        return txn;
    }

    /** 按示范计价口径写只追加收费明细，返回金额 */
    private BigDecimal writeCharge(Map<String, Object> order, BigDecimal actualQty, BigDecimal overrideGross, BigDecimal overrideHours) {
        String basis = String.valueOf(order.get("charge_basis"));
        BigDecimal unitPrice = toDec(order.get("unit_price"));
        BigDecimal basisQty;
        BigDecimal amount;
        switch (basis) {
            case "HOUR" -> {
                basisQty = overrideHours != null ? overrideHours : toDec(order.get("labor_hours"));
                if (basisQty.signum() <= 0) throw new BusinessException(BizCode.BIZ_FAIL, "HOUR 口径需填写 labor_hours(>0)");
                amount = basisQty.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
            }
            case "WEIGHT" -> {
                BigDecimal gross = overrideGross != null ? overrideGross : toDec(order.get("gross_weight"));
                if (gross.signum() <= 0) {
                    Map<String, Object> sku = one("SELECT weight FROM wms_sku WHERE id = ?", toLong(order.get("sku_id")));
                    BigDecimal unitW = sku == null || sku.get("weight") == null ? BigDecimal.ONE : toDec(sku.get("weight"));
                    gross = unitW.multiply(actualQty);
                }
                BigDecimal first = toDec(order.get("first_weight"));
                if (first.signum() <= 0) first = BigDecimal.ONE;
                BigDecimal extraKg = gross.subtract(first).max(BigDecimal.ZERO).setScale(0, RoundingMode.CEILING);
                basisQty = gross;
                amount = unitPrice.add(extraKg.multiply(toDec(order.get("continued_unit_price"))))
                        .setScale(2, RoundingMode.HALF_UP);
            }
            default -> {
                basisQty = actualQty;
                amount = actualQty.multiply(unitPrice).setScale(2, RoundingMode.HALF_UP);
            }
        }
        String orderNo = String.valueOf(order.get("order_no"));
        if (count("SELECT COUNT(*) FROM wms_vas_charge WHERE work_order_no = ?", orderNo) == 0) {
            jdbcTemplate.update("""
                    INSERT INTO wms_vas_charge
                      (id, work_order_no, owner_id, charge_type, charge_basis, basis_qty, unit_price, amount, remark, operator)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, IdWorker.getId(), orderNo, toLong(order.get("owner_id")), order.get("order_type"),
                    basis, basisQty, unitPrice, amount, "V5.4 示范计价口径", operator());
        }
        return amount;
    }

    // ==================== F-07 ~ F-10 越库与直通 ====================

    public Map<String, Object> crossdockCreate(Map<String, Object> body) {
        String mode = str(body, "taskMode");
        if (!TASK_MODES.contains(mode)) throw new BusinessException(BizCode.BIZ_FAIL, "taskMode 必须为 " + TASK_MODES);
        Long stagingLocationId = lng(body, "stagingLocationId");
        if ("CROSS_DOCK".equals(mode) && stagingLocationId != null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "越库（CROSS_DOCK）不落真实库位，stagingLocationId 必须为空");
        }
        if ("FLOW_THROUGH".equals(mode) && stagingLocationId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "直通（FLOW_THROUGH）必须指定集货位 stagingLocationId");
        }
        String inboundNo = str(body, "inboundOrderNo");
        String outboundNo = str(body, "outboundOrderNo");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        BigDecimal planQty = dec(body, "planQty");
        String batchNo = str(body, "batchNo") == null ? "" : str(body, "batchNo");
        if (!StringUtils.hasText(inboundNo) || !StringUtils.hasText(outboundNo)
                || warehouseId == null || ownerId == null || skuId == null || planQty == null || planQty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "inboundOrderNo/outboundOrderNo/warehouseId/ownerId/skuId/planQty 必填");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        if (stagingLocationId != null) requireLocationInWarehouse(stagingLocationId, warehouseId, "集货位");
        requireSku(skuId);

        Map<String, Object> inbound = one("SELECT * FROM wms_inbound_order WHERE order_no = ? AND deleted = 0", inboundNo);
        Map<String, Object> outbound = one("SELECT * FROM wms_outbound_order WHERE order_no = ? AND deleted = 0", outboundNo);
        if (inbound == null || outbound == null) throw new BusinessException(BizCode.NOT_FOUND, "越库关联的入库单或出库单不存在");
        if (!warehouseId.equals(toLong(inbound.get("warehouse_id"))) || !warehouseId.equals(toLong(outbound.get("warehouse_id")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "越库要求入库单与出库单同仓");
        }
        if (!ownerId.equals(toLong(inbound.get("owner_id"))) || !ownerId.equals(toLong(outbound.get("owner_id")))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "越库要求入库单与出库单同货主");
        }
        Map<String, Object> inItem = one("""
                SELECT COALESCE(SUM(expected_qty), 0) qty FROM wms_inbound_order_item
                WHERE order_id = ? AND sku_id = ? AND batch_no = ? AND deleted = 0
                """, toLong(inbound.get("id")), skuId, batchNo);
        Map<String, Object> outItem = one("""
                SELECT COALESCE(SUM(order_qty), 0) qty FROM wms_outbound_order_item
                WHERE order_id = ? AND sku_id = ? AND batch_no = ? AND deleted = 0
                """, toLong(outbound.get("id")), skuId, batchNo);
        BigDecimal inQty = toDec(inItem.get("qty"));
        BigDecimal outQty = toDec(outItem.get("qty"));
        if (inQty.signum() <= 0 || outQty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "入库单或出库单无匹配的 SKU/批次明细");
        }
        BigDecimal used = toDec(one("""
                SELECT COALESCE(SUM(plan_qty), 0) qty FROM wms_crossdock_task
                WHERE inbound_order_no = ? AND outbound_order_no = ? AND sku_id = ? AND batch_no = ?
                  AND status <> 'CANCELLED' AND deleted = 0
                """, inboundNo, outboundNo, skuId, batchNo).get("qty"));
        if (used.add(planQty).compareTo(inQty.min(outQty)) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "越库数量超过入库/出库可用上限：" + plain(inQty.min(outQty)) + "，已建 " + plain(used));
        }

        String reqId = str(body, "requestId");
        return idempotent(reqId, "CROSSDOCK_CREATE", () -> {
            long id = IdWorker.getId();
            String taskNo = nextNo("CD");
            jdbcTemplate.update("""
                    INSERT INTO wms_crossdock_task
                      (id, task_no, task_mode, status, inbound_order_no, outbound_order_no, warehouse_id, owner_id,
                       sku_id, batch_no, plan_qty, done_qty, staging_location_id, remark, request_id,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, 'CREATED', ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, taskNo, mode, inboundNo, outboundNo, warehouseId, ownerId, skuId, batchNo,
                    planQty, stagingLocationId, str(body, "remark"), trimToNull(reqId), operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("taskNo", taskNo);
            r.put("taskMode", mode);
            r.put("status", "CREATED");
            r.put("planQty", plain(planQty));
            return r;
        });
    }

    public Map<String, Object> crossdockConfirm(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "CROSSDOCK_CONFIRM", () -> {
            Map<String, Object> task = requireCrossdock(taskNo);
            guardCrossdock(task);
            Long id = toLong(task.get("id"));
            if (update("UPDATE wms_crossdock_task SET status = 'DONE', done_qty = plan_qty, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0 AND status = 'CREATED'", operator(), id) != 1) {
                throw new BusinessException(BizCode.FIELD_READONLY, "仅草拟越库任务可确认：" + task.get("status"));
            }
            try {
                String mode = String.valueOf(task.get("task_mode"));
                boolean isDock = "CROSS_DOCK".equals(mode);
                long locId = isDock ? CROSS_DOCK_VIRTUAL_LOCATION : toLong(task.get("staging_location_id"));
                BigDecimal qty = toDec(task.get("plan_qty"));
                String inType = isDock ? "CROSS_DOCK_IN" : "FLOW_THROUGH_IN";
                String outType = isDock ? "CROSS_DOCK_OUT" : "FLOW_THROUGH_OUT";
                InventoryKey key = new InventoryKey(toLong(task.get("warehouse_id")), toLong(task.get("owner_id")),
                        toLong(task.get("sku_id")), locId, strOrEmpty(task.get("batch_no")), null, null, "OWNED");
                WmsInventory inv = inventoryCoreService.increaseOnHand(key, qty, inType, taskNo,
                        isDock ? "越库到货（虚拟通道，不落真实库位）" : "直通暂落集货位");
                inventoryCoreService.decreaseOnHand(inv.getId(), qty, outType, taskNo,
                        isDock ? "越库直发（虚拟通道）" : "直通出库（集货位）");
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("taskNo", taskNo);
                r.put("status", "DONE");
                r.put("taskMode", mode);
                r.put("locationId", String.valueOf(locId));
                r.put("txnCount", 2);
                return r;
            } catch (RuntimeException e) {
                update("UPDATE wms_crossdock_task SET status = 'CREATED', done_qty = 0, update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND deleted = 0 AND status = 'DONE'", operator(), id);
                throw e;
            }
        });
    }

    public Map<String, Object> crossdockCancel(Map<String, Object> body) {
        String taskNo = str(body, "taskNo");
        if (!StringUtils.hasText(taskNo)) throw new BusinessException(BizCode.BIZ_FAIL, "taskNo 必填");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "CROSSDOCK_CANCEL", () -> {
            Map<String, Object> task = requireCrossdock(taskNo);
            guardCrossdock(task);
            int n = update("UPDATE wms_crossdock_task SET status = 'CANCELLED', remark = ?, update_by = ?, update_time = NOW() "
                    + "WHERE id = ? AND deleted = 0 AND status = 'CREATED'", str(body, "reason"), operator(), toLong(task.get("id")));
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "当前状态不允许取消：" + task.get("status"));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("taskNo", taskNo);
            r.put("status", "CANCELLED");
            return r;
        });
    }

    public Map<String, Object> crossdockPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "task_no", str(body, "taskNo"), false);
        appendText(where, args, "task_mode", str(body, "taskMode"), false);
        appendText(where, args, "status", str(body, "status"), false);
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            appendWarehouseScope(where, args, "warehouse_id");
        }
        appendOwnerScope(where, args, "owner_id", lng(body, "ownerId"), true);
        int total = count("SELECT COUNT(*) FROM wms_crossdock_task" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_crossdock_task" + where
                + " ORDER BY create_time DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    // ==================== F-05 / F-06 寄售 / VMI ====================

    public Map<String, Object> consignmentIn(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        Long locationId = lng(body, "locationId");
        BigDecimal qty = dec(body, "qty");
        if (warehouseId == null || ownerId == null || skuId == null || locationId == null || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId/locationId/qty(>0) 必填");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        requireLocationInWarehouse(locationId, warehouseId, "寄售库位");
        requireSku(skuId);
        String batchNo = str(body, "batchNo") == null ? "" : str(body, "batchNo");
        String refNo = str(body, "refOrderNo");
        String remark = str(body, "remark");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "CONSIGNMENT_IN", () -> {
            String ledgerNo = nextNo("CS");
            InventoryKey key = new InventoryKey(warehouseId, ownerId, skuId, locationId, batchNo, null, null, CONSIGNMENT);
            WmsInventory inv = inventoryCoreService.increaseOnHand(key, qty, "CONSIGN_IN", ledgerNo,
                    remark == null ? "寄售入库" : remark);
            insertConsignmentLedger(ledgerNo, ownerId, warehouseId, skuId, batchNo, locationId,
                    "CONSIGN_IN", qty, refNo, remark);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ledgerNo", ledgerNo);
            r.put("inventoryId", String.valueOf(inv.getId()));
            r.put("ownerType", CONSIGNMENT);
            r.put("qty", plain(qty));
            return r;
        });
    }

    public Map<String, Object> consignmentOut(Map<String, Object> body) {
        Long inventoryId = lng(body, "inventoryId");
        BigDecimal qty = dec(body, "qty");
        if (inventoryId == null || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "inventoryId/qty(>0) 必填");
        }
        Map<String, Object> inv = one("SELECT * FROM wms_inventory.wms_inventory WHERE id = ? AND deleted = 0", inventoryId);
        if (inv == null) throw new BusinessException(BizCode.NOT_FOUND, "寄售库存行不存在：" + inventoryId);
        if (!CONSIGNMENT.equals(inv.get("owner_type"))) {
            throw new BusinessException(BizCode.FIELD_READONLY, "仅 owner_type=CONSIGNMENT 的寄售库存可走寄售出库");
        }
        ownerScopeGuard.assertOwnerAllowed(toLong(inv.get("owner_id")));
        warehouseScopeGuard.assertWriteWarehouse(toLong(inv.get("warehouse_id")));
        String refNo = str(body, "refOrderNo");
        String remark = str(body, "remark");
        String reqId = str(body, "requestId");
        return idempotent(reqId, "CONSIGNMENT_OUT", () -> {
            String ledgerNo = nextNo("CS");
            inventoryCoreService.decreaseOnHand(inventoryId, qty, "CONSIGN_OUT", ledgerNo,
                    remark == null ? "寄售出库" : remark);
            insertConsignmentLedger(ledgerNo, toLong(inv.get("owner_id")), toLong(inv.get("warehouse_id")),
                    toLong(inv.get("sku_id")), strOrEmpty(inv.get("batch_no")), toLong(inv.get("location_id")),
                    "CONSIGN_OUT", qty, refNo, remark);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ledgerNo", ledgerNo);
            r.put("inventoryId", String.valueOf(inventoryId));
            r.put("qty", plain(qty));
            return r;
        });
    }

    private void insertConsignmentLedger(String ledgerNo, Long ownerId, Long warehouseId, Long skuId,
                                         String batchNo, Long locationId, String txnType, BigDecimal qty,
                                         String refNo, String remark) {
        jdbcTemplate.update("""
                INSERT INTO wms_consignment_ledger
                  (id, ledger_no, owner_id, warehouse_id, sku_id, batch_no, location_id, txn_type,
                   qty, ref_order_no, remark, operator)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, IdWorker.getId(), ledgerNo, ownerId, warehouseId, skuId, batchNo, locationId, txnType,
                qty, refNo, remark, operator());
    }

    public Map<String, Object> consignmentPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 "); // 只追加表：无 deleted 列
        List<Object> args = new ArrayList<>();
        appendText(where, args, "ledger_no", str(body, "ledgerNo"), false);
        appendText(where, args, "txn_type", str(body, "txnType"), false);
        appendOwnerScope(where, args, "owner_id", lng(body, "ownerId"), true);
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            appendWarehouseScope(where, args, "warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_consignment_ledger" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_consignment_ledger" + where
                + " ORDER BY operated_at DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    public Map<String, Object> consignmentStock(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND owner_type = 'CONSIGNMENT' ");
        List<Object> args = new ArrayList<>();
        appendOwnerScope(where, args, "owner_id", lng(body, "ownerId"), true);
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            appendWarehouseScope(where, args, "warehouse_id");
        }
        if (lng(body, "skuId") != null) {
            where.append(" AND sku_id = ? "); args.add(lng(body, "skuId"));
        }
        int total = count("SELECT COUNT(*) FROM wms_inventory.wms_inventory" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_inventory.wms_inventory" + where
                + " ORDER BY id DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        for (Map<String, Object> r : records) {
            r.put("consignmentQty", r.get("qtyOnHand"));
            r.put("normalAvailable", "0");
        }
        return pageResult(total, pn, ps, records);
    }

    // ==================== F-11 ~ F-13 生产入出库与 MES 领退料 ====================

    public Map<String, Object> produceReceipt(Map<String, Object> body) {
        return produce(false, body);
    }

    public Map<String, Object> produceIssue(Map<String, Object> body) {
        return produce(true, body);
    }

    private Map<String, Object> produce(boolean issue, Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        Long locationId = lng(body, "locationId");
        BigDecimal qty = dec(body, "qty");
        if (warehouseId == null || ownerId == null || skuId == null || locationId == null || qty == null || qty.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId/locationId/qty(>0) 必填");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        requireLocationInWarehouse(locationId, warehouseId, "作业库位");
        requireSku(skuId);
        String batchNo = str(body, "batchNo") == null ? "" : str(body, "batchNo");
        String refNo = str(body, "refNo");
        String remark = str(body, "remark");
        String reqId = str(body, "requestId");
        String orderType = issue ? "PRODUCE_ISSUE" : "PRODUCE_IN";
        return idempotent(reqId, issue ? "PRODUCE_ISSUE" : "PRODUCE_IN", () -> {
            String orderNo = nextNo(issue ? "POUT" : "PIN");
            // 老表 wms_inbound_order / wms_outbound_order 的 create_by/update_by 是 bigint：不写 operator()（坑库 #34）
            if (issue) {
                long orderId = IdWorker.getId();
                jdbcTemplate.update("""
                        INSERT INTO wms_outbound_order
                          (id, order_no, order_type, warehouse_id, owner_id, ref_no, status, priority,
                           created_at, updated_at, create_time, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, 'SHIPPED', 0, NOW(), NOW(), NOW(), NOW(), 0)
                        """, orderId, orderNo, orderType, warehouseId, ownerId, refNo);
                jdbcTemplate.update("""
                        INSERT INTO wms_outbound_order_item
                          (id, order_id, line_no, sku_id, batch_no, order_qty, allocated_qty, picked_qty,
                           shipped_qty, status, create_time, update_time, owner_id, deleted)
                        VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, 'SHIPPED', NOW(), NOW(), ?, 0)
                        """, IdWorker.getId(), orderId, skuId, batchNo, qty, qty, qty, qty, ownerId);
                WmsInventory inv = requireOwnedInventory(warehouseId, ownerId, skuId, locationId, batchNo, "生产领料库存");
                inventoryCoreService.decreaseOnHand(inv.getId(), qty, orderType, orderNo,
                        remark == null ? "生产领料" : remark);
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("orderNo", orderNo);
                r.put("orderType", orderType);
                r.put("inventoryId", String.valueOf(inv.getId()));
                r.put("qty", plain(qty));
                return r;
            } else {
                long orderId = IdWorker.getId();
                jdbcTemplate.update("""
                        INSERT INTO wms_inbound_order
                          (id, order_no, order_type, warehouse_id, owner_id, ref_no, status,
                           created_at, updated_at, create_time, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, 'RECEIVED', NOW(), NOW(), NOW(), NOW(), 0)
                        """, orderId, orderNo, orderType, warehouseId, ownerId, refNo);
                jdbcTemplate.update("""
                        INSERT INTO wms_inbound_order_item
                          (id, order_id, line_no, sku_id, batch_no, expected_qty, received_qty, putaway_qty,
                           location_id, status, create_time, update_time, owner_id, deleted)
                        VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, 'RECEIVED', NOW(), NOW(), ?, 0)
                        """, IdWorker.getId(), orderId, skuId, batchNo, qty, qty, qty, locationId, ownerId);
                WmsInventory inv = inventoryCoreService.increaseOnHand(
                        new InventoryKey(warehouseId, ownerId, skuId, locationId, batchNo, null, null, "OWNED"),
                        qty, orderType, orderNo, remark == null ? "生产成品入库" : remark);
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("orderNo", orderNo);
                r.put("orderType", orderType);
                r.put("inventoryId", String.valueOf(inv.getId()));
                r.put("qty", plain(qty));
                return r;
            }
        });
    }

    public Map<String, Object> producePage(Map<String, Object> body) {
        String orderType = str(body, "orderType");
        String orderNo = str(body, "orderNo");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        if (warehouseId != null) warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        if (ownerId != null) ownerScopeGuard.assertQueryAllowed(ownerId);
        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();

        List<Map<String, Object>> all = new ArrayList<>();
        if (!"PRODUCE_ISSUE".equals(orderType)) {
            StringBuilder w = new StringBuilder(" WHERE deleted = 0 AND order_type = 'PRODUCE_IN' ");
            List<Object> a = new ArrayList<>();
            appendText(w, a, "order_no", orderNo, false);
            if (warehouseId != null) { w.append(" AND warehouse_id = ? "); a.add(warehouseId); }
            if (ownerId != null) { w.append(" AND owner_id = ? "); a.add(ownerId); }
            for (Map<String, Object> r : rows("SELECT * FROM wms_inbound_order" + w + " ORDER BY create_time DESC", a.toArray())) {
                r.put("direction", "IN");
                all.add(r);
            }
        }
        if (!"PRODUCE_IN".equals(orderType)) {
            StringBuilder w = new StringBuilder(" WHERE deleted = 0 AND order_type = 'PRODUCE_ISSUE' ");
            List<Object> a = new ArrayList<>();
            appendText(w, a, "order_no", orderNo, false);
            if (warehouseId != null) { w.append(" AND warehouse_id = ? "); a.add(warehouseId); }
            if (ownerId != null) { w.append(" AND owner_id = ? "); a.add(ownerId); }
            for (Map<String, Object> r : rows("SELECT * FROM wms_outbound_order" + w + " ORDER BY create_time DESC", a.toArray())) {
                r.put("direction", "OUT");
                all.add(r);
            }
        }
        if (allowedWhs != null) all.removeIf(r -> !allowedWhs.contains(toLong(r.get("warehouseId"))));
        if (allowedOwners != null) all.removeIf(r -> !allowedOwners.contains(toLong(r.get("ownerId"))));
        if (orderNo != null && !orderNo.isBlank()) {
            String kw = orderNo.toLowerCase();
            all.removeIf(r -> !String.valueOf(r.get("orderNo") == null ? "" : r.get("orderNo")).toLowerCase().contains(kw));
        }
        all.sort((x, y) -> String.valueOf(y.get("createTime") == null ? "" : y.get("createTime"))
                .compareTo(String.valueOf(x.get("createTime") == null ? "" : x.get("createTime"))));
        int pn = pageNum(body), ps = pageSize(body);
        int from = Math.min(all.size(), (pn - 1) * ps);
        int to = Math.min(all.size(), from + ps);
        return pageResult(all.size(), pn, ps, new ArrayList<>(all.subList(from, to)));
    }

    public Map<String, Object> mesMaterial(Map<String, Object> body) {
        String mesNo = str(body, "mesNo");
        String action = str(body, "action");
        if (!StringUtils.hasText(mesNo)) throw new BusinessException(BizCode.BIZ_FAIL, "mesNo 必填");
        if (!"ISSUE".equals(action) && !"RETURN".equals(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "action 必须为 ISSUE / RETURN");
        }
        // 双幂等：同一 mesNo+action 重复推送直接回放，不重复建单、不重复动库存
        Map<String, Object> existing = one("SELECT * FROM wms_mes_material_log WHERE mes_no = ? AND action = ?", mesNo, action);
        if (existing != null) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("mesNo", mesNo);
            r.put("action", action);
            r.put("orderNo", existing.get("order_no"));
            r.put("orderType", existing.get("order_type"));
            r.put("replayed", true);
            return r;
        }
        Map<String, Object> inner = new LinkedHashMap<>(body);
        inner.remove("requestId");
        inner.put("refNo", mesNo);
        Map<String, Object> produced = "ISSUE".equals(action) ? produceIssue(inner) : produceReceipt(inner);
        String reqId = str(body, "requestId");
        jdbcTemplate.update("""
                INSERT INTO wms_mes_material_log
                  (id, mes_no, action, request_id, order_type, order_no, warehouse_id, owner_id, sku_id,
                   batch_no, location_id, qty, operator)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, IdWorker.getId(), mesNo, action, reqId == null ? mesNo + "-" + action : reqId,
                produced.get("orderType"), produced.get("orderNo"), lng(body, "warehouseId"),
                lng(body, "ownerId"), lng(body, "skuId"), str(body, "batchNo") == null ? "" : str(body, "batchNo"),
                lng(body, "locationId"), dec(body, "qty"), operator());
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("mesNo", mesNo);
        r.put("action", action);
        r.put("orderNo", produced.get("orderNo"));
        r.put("orderType", produced.get("orderType"));
        r.put("inventoryId", produced.get("inventoryId"));
        r.put("replayed", false);
        return r;
    }

    public Map<String, Object> mesLogPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 "); // 只追加表：无 deleted 列
        List<Object> args = new ArrayList<>();
        appendText(where, args, "mes_no", str(body, "mesNo"), false);
        appendText(where, args, "action", str(body, "action"), false);
        appendOwnerScope(where, args, "owner_id", lng(body, "ownerId"), true);
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
            where.append(" AND warehouse_id = ? "); args.add(warehouseId);
        } else {
            appendWarehouseScope(where, args, "warehouse_id");
        }
        int total = count("SELECT COUNT(*) FROM wms_mes_material_log" + where, args.toArray());
        int pn = pageNum(body), ps = pageSize(body);
        List<Map<String, Object>> records = rows("SELECT * FROM wms_mes_material_log" + where
                + " ORDER BY operated_at DESC LIMIT ? OFFSET ?", concat(args, ps, (pn - 1) * ps));
        return pageResult(total, pn, ps, records);
    }

    // ==================== 公共校验与辅助 ====================

    private Map<String, Object> requireVas(String orderNo) {
        Map<String, Object> o = one("SELECT * FROM wms_vas_work_order WHERE order_no = ? AND deleted = 0", orderNo);
        if (o == null) throw new BusinessException(BizCode.NOT_FOUND, "增值工单不存在：" + orderNo);
        return o;
    }

    private void guardVasOrder(Map<String, Object> o) {
        ownerScopeGuard.assertOwnerAllowed(toLong(o.get("owner_id")));
        warehouseScopeGuard.assertWriteWarehouse(toLong(o.get("warehouse_id")));
    }

    private Map<String, Object> requireCrossdock(String taskNo) {
        Map<String, Object> t = one("SELECT * FROM wms_crossdock_task WHERE task_no = ? AND deleted = 0", taskNo);
        if (t == null) throw new BusinessException(BizCode.NOT_FOUND, "越库任务不存在：" + taskNo);
        return t;
    }

    private void guardCrossdock(Map<String, Object> t) {
        ownerScopeGuard.assertOwnerAllowed(toLong(t.get("owner_id")));
        warehouseScopeGuard.assertWriteWarehouse(toLong(t.get("warehouse_id")));
    }

    private WmsInventory requireOwnedInventory(long wh, long owner, long sku, long loc, String batch, String label) {
        List<WmsInventory> list = jdbcTemplate.query("""
                SELECT * FROM wms_inventory.wms_inventory
                WHERE warehouse_id = ? AND owner_id = ? AND sku_id = ? AND location_id = ?
                  AND batch_no = ? AND owner_type = 'OWNED' AND deleted = 0
                """, (rs, i) -> {
            WmsInventory inv = new WmsInventory();
            inv.setId(rs.getLong("id"));
            inv.setWarehouseId(rs.getLong("warehouse_id"));
            inv.setOwnerId(rs.getLong("owner_id"));
            inv.setSkuId(rs.getLong("sku_id"));
            inv.setLocationId(rs.getLong("location_id"));
            inv.setBatchNo(rs.getString("batch_no"));
            inv.setOwnerType(rs.getString("owner_type"));
            inv.setQtyOnHand(rs.getBigDecimal("qty_on_hand"));
            inv.setQtyAllocated(rs.getBigDecimal("qty_allocated"));
            inv.setQtyLocked(rs.getBigDecimal("qty_locked"));
            inv.setQtyAvailable(rs.getBigDecimal("qty_available"));
            return inv;
        }, wh, owner, sku, loc, batch);
        if (list.isEmpty()) throw new BusinessException(BizCode.NOT_FOUND, label + "不存在：" + wh + "/" + owner + "/" + sku + "/" + loc + "/" + batch);
        return list.get(0);
    }

    private void requireLocationInWarehouse(Long locationId, Long warehouseId, String label) {
        if (count("SELECT COUNT(*) FROM wms_location WHERE id = ? AND warehouse_id = ? AND deleted = 0", locationId, warehouseId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, label + "不属于指定仓库：" + locationId);
        }
    }

    private void requireSku(Long skuId) {
        if (count("SELECT COUNT(*) FROM wms_sku WHERE id = ? AND deleted = 0", skuId) == 0) {
            throw new BusinessException(BizCode.NOT_FOUND, "SKU 不存在：" + skuId);
        }
    }

    private void transition(String table, Long id, String expect, String next, String extraSet, Object... extraArgs) {
        StringBuilder sql = new StringBuilder("UPDATE ").append(table).append(" SET status = ? ");
        List<Object> args = new ArrayList<>();
        args.add(next);
        if (StringUtils.hasText(extraSet)) {
            sql.append(", ").append(extraSet).append(" ");
            args.addAll(Arrays.asList(extraArgs));
        }
        sql.append(", update_by = ?, update_time = NOW() WHERE id = ? AND status = ? AND deleted = 0");
        args.add(operator());
        args.add(id);
        args.add(expect);
        if (jdbcTemplate.update(sql.toString(), args.toArray()) != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY,
                    "状态跃迁被拒：" + expect + " → " + next + "（单据不存在或已被其他操作处理）");
        }
    }

    private void appendOwnerScope(StringBuilder where, List<Object> args, String col, Long requested, boolean query) {
        if (requested != null) {
            if (query) ownerScopeGuard.assertQueryAllowed(requested);
            else ownerScopeGuard.assertOwnerAllowed(requested);
            where.append(" AND ").append(col).append(" = ? ");
            args.add(requested);
            return;
        }
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    private void appendWarehouseScope(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    private void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        if (!StringUtils.hasText(v)) return;
        where.append(" AND ").append(col);
        if (like) {
            where.append(" LIKE ? ");
            args.add("%" + v.trim() + "%");
        } else {
            where.append(" = ? ");
            args.add(v.trim());
        }
    }

    private Object[] concat(List<Object> args, int limit, int offset) {
        List<Object> all = new ArrayList<>(args);
        all.add(limit);
        all.add(offset);
        return all.toArray();
    }

    private Map<String, Object> pageResult(int total, int pageNum, int pageSize, List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1 : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return 10;
        int n = Integer.parseInt(String.valueOf(v).trim());
        return Math.min(200, Math.max(1, n));
    }

    private int update(String sql, Object... args) {
        return jdbcTemplate.update(sql, args);
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = jdbcTemplate.queryForList(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> raw = jdbcTemplate.queryForList(sql, args);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object val = e.getValue();
                if (val != null && ("id".equals(key) || key.endsWith("Id"))) {
                    val = String.valueOf(val);
                }
                row.put(key, val);
            }
            out.add(row);
        }
        return out;
    }

    private static String camel(String s) {
        if (s == null) return null;
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') up = true;
            else if (up) { sb.append(Character.toUpperCase(c)); up = false; }
            else sb.append(Character.toLowerCase(c));
        }
        return sb.toString();
    }

    private <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay = StringUtils.hasText(requestId)
                ? idempotentService.beginOrReplay(requestId.trim(), action, "") : null;
        if (replay != null) {
            @SuppressWarnings("unchecked")
            T r = (T) replay;
            return r;
        }
        try {
            Map<String, Object> result = body.get();
            if (StringUtils.hasText(requestId)) {
                idempotentService.finish(requestId.trim(), result);
            }
            @SuppressWarnings("unchecked")
            T r = (T) result;
            return r;
        } catch (RuntimeException e) {
            if (StringUtils.hasText(requestId)) {
                try {
                    jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", requestId.trim());
                } catch (RuntimeException ignored) {
                    // 清理失败不掩盖业务异常
                }
            }
            throw e;
        }
    }

    private static String nextNo(String prefix) {
        return prefix + LocalDateTime.now().format(NO_FMT)
                + String.format("%03d", ThreadLocalRandom.current().nextInt(1000));
    }

    private static String operator() {
        String u = com.wms_warehouse.common.context.UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) return null;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String strOrEmpty(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static String trimToNull(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static BigDecimal dec(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return null;
        return new BigDecimal(String.valueOf(v).trim());
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        if (v instanceof Number n) return n.longValue();
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static BigDecimal toDec(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
    }
}
