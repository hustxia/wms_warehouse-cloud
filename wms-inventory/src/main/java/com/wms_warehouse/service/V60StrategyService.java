package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsAllocation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V6.0 规则引擎与策略可配置：策略目录与列转行规则、FIFO/FEFO 切换、决策留痕与 12 条业务落点。
 *
 * <p>数据源约定：本服务**不加 @DS、不加 @Transactional**——新表全在主库 wms_warehouse；
 * 一切库存占用经 {@link InventoryCoreService} 的 {@code @DS("inv")} 独立事务；
 * 读库存显式 {@code wms_inventory.wms_inventory} schema；失败时补偿主库占位状态。
 *
 * <p>既有 FEFO 语义（{@code WmsInventoryMapper.selectAvailableForFefo}）零改动；
 * 本服务仅按策略规则行排序候选库存，默认 FEFO 排序键与既有 SQL 一致。
 */
@Service
public class V60StrategyService {

    private static final DateTimeFormatter NO_FMT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final Map<String, List<String>> ACTIONS = Map.ofEntries(
            Map.entry("ALLOC_FIFO_FEFO", List.of("FIFO", "FEFO", "NEAR_EXPIRY")),
            Map.entry("PICK_STRATEGY", List.of("FIFO", "FEFO", "NEAR_EXPIRY")),
            Map.entry("WAVE_STRATEGY", List.of("BY_CARRIER", "BY_ORDER", "BY_ZONE")),
            Map.entry("ORDER_SPLIT", List.of("AVAILABLE", "EXPIRY", "CARRIER")),
            Map.entry("CARRIER_SELECT", List.of("LOWEST_COST", "FASTEST", "BALANCED")),
            Map.entry("LOCATION_ASSIGN", List.of("ABC_ZONE", "TEMP_ISOLATION", "NEAR_PICK")),
            Map.entry("REPLENISH_RULE", List.of("MIN_STOCK", "ORDER_POINT")),
            Map.entry("ORDER_MERGE", List.of("SAME_CARRIER", "SAME_ZONE", "SAME_SKU")),
            Map.entry("TASK_PRIORITY", List.of("URGENT_FIRST", "FIFO_BY_CREATE", "EXPIRY_FIRST")),
            Map.entry("PICK_PATH", List.of("SNAKE", "ZIGZAG", "SHORTEST")),
            Map.entry("BILLING_TIER", List.of("TIERED_PROGRESSIVE", "TIERED_FLAT")));

    private static final Map<String, String> BIZ_TYPES = Map.ofEntries(
            Map.entry("ALLOC_FIFO_FEFO", "ALLOCATE"),
            Map.entry("PICK_STRATEGY", "PICK"),
            Map.entry("WAVE_STRATEGY", "WAVE"),
            Map.entry("ORDER_SPLIT", "SPLIT"),
            Map.entry("CARRIER_SELECT", "CARRIER"),
            Map.entry("LOCATION_ASSIGN", "LOCATION"),
            Map.entry("REPLENISH_RULE", "REPLENISH"),
            Map.entry("ORDER_MERGE", "MERGE"),
            Map.entry("TASK_PRIORITY", "PRIORITY"),
            Map.entry("PICK_PATH", "PATH"),
            Map.entry("BILLING_TIER", "BILLING"));

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private InventoryCoreService inventoryCoreService;
    @Autowired
    private WmsAllocationService allocationService;
    @Autowired
    private WmsIdempotentService idempotentService;

    // ==================== meta ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("strategies", ACTIONS);
        enums.put("allocationActions", ACTIONS.get("ALLOC_FIFO_FEFO"));
        enums.put("splitModes", ACTIONS.get("ORDER_SPLIT"));
        enums.put("pathStatuses", List.of("SUGGESTED", "ACCEPTED", "OVERRIDDEN"));
        enums.put("tierCalcModes", List.of("TIERED_PROGRESSIVE", "TIERED_FLAT"));
        enums.put("tempZones", List.of("NORMAL", "CHILL", "FROZEN", "HAZMAT"));
        out.put("enums", enums);

        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        out.put("owners", owners);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        out.put("warehouses", warehouses);
        out.put("skus", rows("SELECT id, sku_code, sku_name, weight FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        out.put("locations", rows("SELECT id, location_code, warehouse_id, zone_id, row_no, col_no, temp_zone FROM wms_location WHERE deleted = 0 ORDER BY id"));
        out.put("carriers", rows("SELECT id, carrier_code, carrier_name, service_level, status FROM wms_carrier WHERE deleted = 0 AND status = 1 ORDER BY id"));
        out.put("strategyDefs", rows("SELECT * FROM wms_strategy_def WHERE deleted = 0 AND enabled = 1 ORDER BY id"));
        out.put("billingRules", rows("SELECT id, owner_id, fee_type, fee_name, unit_price, calc_mode FROM wms_billing_rule WHERE deleted = 0 AND status = 1 ORDER BY id"));
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).collect(Collectors.toList()));
        out.put("currentUser", operator());
        return out;
    }

    // ==================== 策略配置（列转行，切换零 DDL） ====================

    public Map<String, Object> strategyPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE r.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "r.strategy_code", str(body, "strategyCode"), false);
        appendText(where, args, "r.rule_code", str(body, "ruleCode"), true);
        if (str(body, "enabled") != null) {
            where.append(" AND r.enabled = ? ");
            args.add(Integer.parseInt(str(body, "enabled")));
        }
        Long wh = lng(body, "warehouseId");
        if (wh != null) where.append(" AND (r.scope_warehouse_id = 0 OR r.scope_warehouse_id = ?) ").append(wh);
        Long owner = lng(body, "ownerId");
        if (owner != null) {
            where.append(" AND (r.scope_owner_id = 0 OR r.scope_owner_id = ?) ");
            args.add(owner);
        }
        appendOwnerScope(where, args, "r.scope_owner_id");
        appendWarehouseScope(where, args, "r.scope_warehouse_id");
        String base = " FROM wms_strategy_rule r LEFT JOIN wms_strategy_def d ON d.strategy_code = r.strategy_code ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("""
                SELECT r.*, d.strategy_name, d.strategy_group, d.requirement_codes
                 """ + base + where + " ORDER BY r.strategy_code, r.priority, r.id LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    public Map<String, Object> strategySave(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        String strategyCode = str(body, "strategyCode");
        String ruleCode = str(body, "ruleCode");
        String ruleName = str(body, "ruleName");
        String actionCode = str(body, "actionCode");
        requireStrategy(strategyCode, actionCode);
        if (!StringUtils.hasText(ruleCode) || !StringUtils.hasText(ruleName)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ruleCode/ruleName 必填");
        }
        long scopeWh = lng(body, "scopeWarehouseId") == null ? 0L : lng(body, "scopeWarehouseId");
        long scopeOwner = lng(body, "scopeOwnerId") == null ? 0L : lng(body, "scopeOwnerId");
        if (scopeWh != 0) warehouseScopeGuard.assertWriteWarehouse(scopeWh);
        if (scopeOwner != 0) ownerScopeGuard.assertOwnerAllowed(scopeOwner);
        int priority = lng(body, "priority") == null ? 100 : lng(body, "priority").intValue();
        String matchJson = jsonArg(body, "match", "matchJson");
        String actionJson = jsonArg(body, "action", "actionJson");
        String remark = str(body, "remark");
        int enabled = lng(body, "enabled") == null ? 1 : lng(body, "enabled").intValue();
        if (enabled != 0 && enabled != 1) throw new BusinessException(BizCode.BIZ_FAIL, "enabled 必须为 0/1");
        Long ruleId = lng(body, "id");
        return idempotent(reqId, "V60_STRATEGY_SAVE", () -> {
            long targetId;
            if (ruleId != null) {
                targetId = ruleId;
                int n = update("""
                        UPDATE wms_strategy_rule
                        SET rule_name = ?, priority = ?, match_json = ?, action_code = ?, action_json = ?,
                            enabled = ?, remark = ?, update_by = ?, update_time = NOW()
                        WHERE id = ? AND deleted = 0
                        """, ruleName, priority, matchJson, actionCode, actionJson, enabled, remark, operator(), targetId);
                if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "规则不存在或已删除");
            } else {
                targetId = IdWorker.getId();
                jdbcTemplate.update("""
                        INSERT INTO wms_strategy_rule
                          (id, strategy_code, scope_warehouse_id, scope_owner_id, rule_code, rule_name, priority,
                           match_json, action_code, action_json, enabled, remark,
                           create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                        """, targetId, strategyCode, scopeWh, scopeOwner, ruleCode, ruleName, priority,
                        matchJson, actionCode, actionJson, enabled, remark, operator(), operator());
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(targetId));
            r.put("strategyCode", strategyCode);
            r.put("ruleCode", ruleCode);
            r.put("actionCode", actionCode);
            r.put("enabled", enabled);
            logDecision(strategyCode, ruleCode, actionCode, "CONFIG", ruleCode, scopeWh, scopeOwner, reqId,
                    body, r, "列转行保存策略规则，零 DDL");
            return r;
        });
    }

    public Map<String, Object> strategyToggle(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        Long ruleId = lng(body, "ruleId");
        Long enabled = lng(body, "enabled");
        if (ruleId == null || enabled == null || (enabled != 0 && enabled != 1)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ruleId 与 enabled(0/1) 必填");
        }
        List<Map<String, Object>> ruleList = rows("SELECT * FROM wms_strategy_rule WHERE id = ? AND deleted = 0", ruleId);
        if (ruleList.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "规则不存在");
        Map<String, Object> rule = ruleList.get(0);
        String strategyCode = str(rule, "strategyCode");
        if (enabled == 0) {
            int active = count("SELECT COUNT(*) FROM wms_strategy_rule WHERE strategy_code = ? AND enabled = 1 AND deleted = 0", strategyCode);
            if (active <= 1) throw new BusinessException(BizCode.FIELD_READONLY, "每个策略至少保留 1 条启用规则");
        }
        return idempotent(reqId, "V60_STRATEGY_TOGGLE", () -> {
            int n = update("UPDATE wms_strategy_rule SET enabled = ?, update_by = ?, update_time = NOW() WHERE id = ? AND deleted = 0",
                    enabled.intValue(), operator(), ruleId);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "规则状态跃迁失败");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(ruleId));
            r.put("strategyCode", strategyCode);
            r.put("ruleCode", str(rule, "ruleCode"));
            r.put("enabled", enabled);
            logDecision(strategyCode, str(rule, "ruleCode"), str(rule, "actionCode"), "CONFIG", str(rule, "ruleCode"),
                    toLong(rule.get("scopeWarehouseId")), toLong(rule.get("scopeOwnerId")), reqId,
                    body, r, "启用/停用策略规则，零 DDL");
            return r;
        });
    }

    /** 切换生效动作：只改规则行 action_code（零 DDL），默认 FEFO 语义不被破坏。 */
    public Map<String, Object> strategySwitch(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        String strategyCode = str(body, "strategyCode");
        String actionCode = str(body, "actionCode");
        requireStrategy(strategyCode, actionCode);
        long scopeWh = lng(body, "scopeWarehouseId") == null ? 0L : lng(body, "scopeWarehouseId");
        long scopeOwner = lng(body, "scopeOwnerId") == null ? 0L : lng(body, "scopeOwnerId");
        if (scopeWh != 0) warehouseScopeGuard.assertWriteWarehouse(scopeWh);
        if (scopeOwner != 0) ownerScopeGuard.assertOwnerAllowed(scopeOwner);
        String ruleCode = str(body, "ruleCode");
        return idempotent(reqId, "V60_STRATEGY_SWITCH", () -> {
            StringBuilder sql = new StringBuilder("""
                    UPDATE wms_strategy_rule
                    SET action_code = ?, update_by = ?, update_time = NOW()
                    WHERE strategy_code = ? AND enabled = 1 AND deleted = 0
                      AND scope_warehouse_id = ? AND scope_owner_id = ?
                    """);
            List<Object> args = new ArrayList<>(List.of(actionCode, operator(), strategyCode, scopeWh, scopeOwner));
            if (StringUtils.hasText(ruleCode)) {
                sql.append(" AND rule_code = ? ");
                args.add(ruleCode);
            }
            int n = update(sql.toString(), args.toArray());
            if (n < 1) throw new BusinessException(BizCode.FIELD_READONLY, "无匹配启用规则可切换");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("strategyCode", strategyCode);
            r.put("actionCode", actionCode);
            r.put("scopeWarehouseId", String.valueOf(scopeWh));
            r.put("scopeOwnerId", String.valueOf(scopeOwner));
            r.put("affectedRules", n);
            logDecision(strategyCode, ruleCode, actionCode, "CONFIG", strategyCode, scopeWh, scopeOwner, reqId,
                    body, r, "策略切换只更新规则行，零 DDL");
            return r;
        });
    }

    public Map<String, Object> strategyEffective(Map<String, Object> body) {
        String strategyCode = str(body, "strategyCode");
        requireStrategyDef(strategyCode);
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        if (warehouseId != null) warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        if (ownerId != null) ownerScopeGuard.assertQueryAllowed(ownerId);
        Map<String, Object> rule = resolveRule(strategyCode, warehouseId, ownerId, str(body, "carrier"));
        return effectiveView(strategyCode, rule);
    }

    // ==================== F-01 / F-02 候选与策略驱动分配 ====================

    public Map<String, Object> strategyCandidates(Map<String, Object> body) {
        String strategyCode = str(body, "strategyCode") == null ? "ALLOC_FIFO_FEFO" : str(body, "strategyCode");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        if (warehouseId == null || ownerId == null || skuId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId 必填");
        }
        warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        ownerScopeGuard.assertQueryAllowed(ownerId);
        Map<String, Object> rule = resolveRule(strategyCode, warehouseId, ownerId, str(body, "carrier"));
        String actionCode = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
        if (!ACTIONS.getOrDefault(strategyCode, List.of()).contains(actionCode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "actionCode 不属于策略 " + strategyCode + "：" + ACTIONS.get(strategyCode));
        }
        List<Map<String, Object>> cands = candidates(warehouseId, ownerId, skuId, actionCode);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("strategyCode", strategyCode);
        out.put("actionCode", actionCode);
        out.put("ruleCode", str(rule, "ruleCode"));
        out.put("candidates", cands);
        out.put("total", cands.size());
        return out;
    }

    /** 策略驱动的库存占用：唯一写库存入口 InventoryCoreService，必写流水与决策留痕。 */
    public Map<String, Object> strategyAllocate(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        String strategyCode = str(body, "strategyCode") == null ? "ALLOC_FIFO_FEFO" : str(body, "strategyCode");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        String orderNo = str(body, "orderNo");
        BigDecimal need = dec(body, "qty");
        if (warehouseId == null || ownerId == null || skuId == null || !StringUtils.hasText(orderNo)
                || need == null || need.signum() <= 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId/orderNo/qty(>0) 必填");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        requireStrategyDef(strategyCode);
        if (str(body, "actionCode") != null && !ACTIONS.get(strategyCode).contains(str(body, "actionCode"))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "actionCode 不属于策略 " + strategyCode);
        }
        Long orderId = lng(body, "orderId");
        Long itemId = lng(body, "itemId");
        return idempotent(reqId, "V60_ALLOCATE", () -> {
            Map<String, Object> rule = resolveRule(strategyCode, warehouseId, ownerId, str(body, "carrier"));
            String actionCode = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
            List<Map<String, Object>> cands = candidates(warehouseId, ownerId, skuId, actionCode);
            List<Map<String, Object>> slices = new ArrayList<>();
            BigDecimal remain = need;
            for (Map<String, Object> inv : cands) {
                if (remain.signum() <= 0) break;
                BigDecimal available = nz(inv.get("qtyOnHand"))
                        .subtract(nz(inv.get("qtyAllocated")))
                        .subtract(nz(inv.get("qtyLocked")));
                if (available.signum() <= 0) continue;
                BigDecimal take = available.min(remain);
                long invId = toLong(inv.get("id"));
                // 库存唯一写入口；tryAllocate 同一事务写 wms_inventory_txn（qty_change=0）
                if (!inventoryCoreService.tryAllocate(invId, take, orderNo)) continue;
                WmsAllocation alloc = new WmsAllocation();
                alloc.setOrderId(orderId == null ? 0L : orderId);
                alloc.setItemId(itemId == null ? 0L : itemId);
                alloc.setInventoryId(invId);
                alloc.setOwnerId(ownerId);
                alloc.setSkuId(skuId);
                alloc.setLocationId(toLong(inv.get("locationId")));
                alloc.setBatchNo(str(inv, "batchNo") == null ? "" : str(inv, "batchNo"));
                alloc.setAllocatedQty(take);
                alloc.setStatus(1);
                alloc.setCreatedAt(LocalDateTime.now());
                allocationService.save(alloc);
                Map<String, Object> slice = new LinkedHashMap<>();
                slice.put("inventoryId", String.valueOf(invId));
                slice.put("locationId", String.valueOf(inv.get("locationId")));
                slice.put("batchNo", inv.get("batchNo"));
                slice.put("expiryDate", inv.get("expiryDate") == null ? null : String.valueOf(inv.get("expiryDate")));
                slice.put("productionDate", inv.get("productionDate") == null ? null : String.valueOf(inv.get("productionDate")));
                slice.put("qty", plain(take));
                slices.add(slice);
                remain = remain.subtract(take);
            }
            if (remain.signum() > 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "可用量不足，策略分配未能满足 " + plain(need));
            }
            BigDecimal allocated = need.subtract(remain);
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("strategyCode", strategyCode);
            r.put("actionCode", actionCode);
            r.put("ruleCode", str(rule, "ruleCode"));
            r.put("orderNo", orderNo);
            r.put("allocatedQty", plain(allocated));
            r.put("slices", slices);
            Map<String, Object> logInput = new LinkedHashMap<>(body);
            logInput.put("qty", plain(need));
            Map<String, Object> logResult = new LinkedHashMap<>(r);
            logResult.put("slices", slices.size());
            Map<String, Object> logged = logDecision(strategyCode, str(rule, "ruleCode"), actionCode, "ALLOCATE",
                    orderNo, warehouseId, ownerId, reqId, logInput, logResult,
                    "按 " + actionCode + " 策略排序候选库存并经库存核心占用");
            r.put("decisionId", logged.get("decisionId"));
            return r;
        });
    }

    // ==================== F-02 / F-11 拣货建议与路径覆盖 ====================

    public Map<String, Object> pickAdvise(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        String orderNo = str(body, "orderNo");
        if (warehouseId == null || ownerId == null || skuId == null || !StringUtils.hasText(orderNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId/orderNo 必填");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        return idempotent(reqId, "V60_PICK_ADVISE", () -> {
            Map<String, Object> pickRule = resolveRule("PICK_STRATEGY", warehouseId, ownerId, str(body, "carrier"));
            String pickAction = str(body, "actionCode") == null ? str(pickRule, "actionCode") : str(body, "actionCode");
            if (!ACTIONS.get("PICK_STRATEGY").contains(pickAction)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "拣货 actionCode 必须为 " + ACTIONS.get("PICK_STRATEGY"));
            }
            Map<String, Object> pathRule = resolveRule("PICK_PATH", warehouseId, ownerId, null);
            String pathAction = str(pathRule, "actionCode");
            List<Map<String, Object>> cands = candidates(warehouseId, ownerId, skuId, pickAction);
            List<Map<String, Object>> picks = new ArrayList<>();
            List<Map<String, Object>> locs = new ArrayList<>();
            for (Map<String, Object> c : cands) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("inventoryId", String.valueOf(c.get("id")));
                p.put("locationId", String.valueOf(c.get("locationId")));
                p.put("batchNo", c.get("batchNo"));
                p.put("expiryDate", c.get("expiryDate"));
                p.put("availableQty", plain(nz(c.get("qtyOnHand")).subtract(nz(c.get("qtyAllocated"))).subtract(nz(c.get("qtyLocked")))));
                picks.add(p);
                Map<String, Object> loc = one("SELECT id, location_code, row_no, col_no FROM wms_location WHERE id = ? AND deleted = 0", toLong(c.get("locationId")));
                if (loc != null) locs.add(loc);
            }
            PathResult path = buildPath(locs, pathAction);
            String adviceNo = nextNo("V60-PATH");
            long id = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_pick_path_advice
                      (id, advice_no, order_no, warehouse_id, strategy_code, rule_code, suggested_path,
                       location_ids, distance_m, status, request_id, create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, 'PICK_PATH', ?, ?, ?, ?, 'SUGGESTED', ?, ?, NOW(), ?, NOW(), 0)
                    """, id, adviceNo, orderNo, warehouseId, str(pathRule, "ruleCode"), path.path, path.locationIds,
                    path.distance, trimToNull(reqId), operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("adviceNo", adviceNo);
            r.put("orderNo", orderNo);
            r.put("pickAction", pickAction);
            r.put("pickRuleCode", str(pickRule, "ruleCode"));
            r.put("pathAction", pathAction);
            r.put("pathRuleCode", str(pathRule, "ruleCode"));
            r.put("picks", picks);
            r.put("suggestedPath", path.path);
            r.put("distanceM", path.distance.toPlainString());
            r.put("status", "SUGGESTED");
            Map<String, Object> logged = logDecision("PICK_STRATEGY", str(pickRule, "ruleCode"), pickAction,
                    "PICK", orderNo, warehouseId, ownerId, reqId, body,
                    Map.of("pickCount", picks.size(), "adviceNo", adviceNo),
                    "按 " + pickAction + " 生成拣货建议，按 " + pathAction + " 生成建议路径");
            logDecision("PICK_PATH", str(pathRule, "ruleCode"), pathAction, "PATH", orderNo,
                    warehouseId, ownerId, reqId, body, Map.of("suggestedPath", path.path),
                    "只给建议路径，人工可覆盖并记原因");
            r.put("decisionId", logged.get("decisionId"));
            return r;
        });
    }

    public Map<String, Object> pickPathOverride(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        String adviceNo = str(body, "adviceNo");
        String overridePath = str(body, "overridePath");
        String overrideReason = str(body, "overrideReason");
        if (!StringUtils.hasText(adviceNo) || !StringUtils.hasText(overridePath) || !StringUtils.hasText(overrideReason)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "adviceNo/overridePath/overrideReason 均必填，覆盖必须记原因");
        }
        // rows() 归一化驼峰，后续 advice.get("warehouseId") / str(advice, "orderNo") 才取得到值
        List<Map<String, Object>> adviceList = rows("SELECT * FROM wms_pick_path_advice WHERE advice_no = ? AND deleted = 0", adviceNo);
        if (adviceList.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "路径建议不存在");
        Map<String, Object> advice = adviceList.get(0);
        Long warehouseId = toLong(advice.get("warehouseId"));
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        return idempotent(reqId, "V60_PATH_OVERRIDE", () -> {
            int n = update("""
                    UPDATE wms_pick_path_advice
                    SET status = 'OVERRIDDEN', override_path = ?, override_reason = ?,
                        update_by = ?, update_time = NOW()
                    WHERE advice_no = ? AND status = 'SUGGESTED' AND deleted = 0
                    """, overridePath, overrideReason, operator(), adviceNo);
            if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "仅 SUGGESTED 状态允许覆盖");
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("adviceNo", adviceNo);
            r.put("status", "OVERRIDDEN");
            r.put("overridePath", overridePath);
            r.put("overrideReason", overrideReason);
            logDecision("PICK_PATH", str(advice, "ruleCode"), "OVERRIDE", "PATH", str(advice, "orderNo"),
                    warehouseId, null, reqId, body, r, "人工覆盖建议路径：" + overrideReason);
            return r;
        });
    }

    // ==================== F-03 / F-09 波次与订单合并 ====================

    public Map<String, Object> wavePlan(Map<String, Object> body) {
        String strategyCode = "WAVE_STRATEGY";
        Map<String, Object> rule = resolveRule(strategyCode,
                lng(body, "warehouseId"), lng(body, "ownerId"), str(body, "carrier"));
        String action = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
        if (!ACTIONS.get(strategyCode).contains(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "波次 actionCode 必须为 " + ACTIONS.get(strategyCode));
        }
        List<Map<String, Object>> orders = queryOutboundOrders(body);
        int maxOrders = intJson(str(rule, "actionJson"), "maxOrders", 50);
        Map<String, List<Map<String, Object>>> groups = new LinkedHashMap<>();
        Map<Long, Long> orderZones = action.equals("BY_ZONE") ? orderZoneMap(orders) : Map.of();
        for (Map<String, Object> o : orders) {
            String key;
            if ("BY_ORDER".equals(action)) {
                key = str(o, "orderNo");
            } else if ("BY_ZONE".equals(action)) {
                key = "ZONE-" + orderZones.getOrDefault(toLong(o.get("id")), 0L);
            } else {
                key = str(o, "carrier") == null ? "未指定承运商" : str(o, "carrier");
            }
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(o);
        }
        List<Map<String, Object>> waves = new ArrayList<>();
        int idx = 1;
        for (Map.Entry<String, List<Map<String, Object>>> e : groups.entrySet()) {
            List<Map<String, Object>> picked = e.getValue().stream().limit(maxOrders).toList();
            Map<String, Object> w = new LinkedHashMap<>();
            w.put("waveNo", nextNo("V60-W" + idx++));
            w.put("groupKey", e.getKey());
            w.put("orderCount", picked.size());
            w.put("truncated", e.getValue().size() > maxOrders);
            w.put("maxOrders", maxOrders);
            w.put("orders", picked.stream().map(o -> o.get("orderNo")).collect(Collectors.toList()));
            waves.add(w);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("strategyCode", strategyCode);
        r.put("actionCode", action);
        r.put("ruleCode", str(rule, "ruleCode"));
        r.put("waves", waves);
        Map<String, Object> logged = logDecision(strategyCode, str(rule, "ruleCode"), action, "WAVE",
                str(body, "orderNo"), lng(body, "warehouseId"), lng(body, "ownerId"), str(body, "requestId"),
                body, Map.of("waveCount", waves.size()), "按 " + action + " 策略生成波次分组（合并 V5.3 波次模板）");
        r.put("decisionId", logged.get("decisionId"));
        return r;
    }

    public Map<String, Object> orderMergePlan(Map<String, Object> body) {
        String strategyCode = "ORDER_MERGE";
        Map<String, Object> rule = resolveRule(strategyCode,
                lng(body, "warehouseId"), lng(body, "ownerId"), str(body, "carrier"));
        String action = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
        if (!ACTIONS.get(strategyCode).contains(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "合并 actionCode 必须为 " + ACTIONS.get(strategyCode));
        }
        List<Map<String, Object>> orders = queryOutboundOrders(body);
        int maxOrders = intJson(str(rule, "actionJson"), "maxOrders", 20);
        Map<Long, Long> orderZones = "SAME_ZONE".equals(action) ? orderZoneMap(orders) : Map.of();
        Map<String, Long> orderSkus = "SAME_SKU".equals(action) ? orderFirstSkuMap(orders) : Map.of();
        Map<String, List<String>> groups = new LinkedHashMap<>();
        for (Map<String, Object> o : orders) {
            String key;
            if ("SAME_ZONE".equals(action)) key = "Z" + orderZones.getOrDefault(toLong(o.get("id")), 0L);
            else if ("SAME_SKU".equals(action)) key = "SKU" + orderSkus.getOrDefault(toLong(o.get("id")), 0L);
            else key = "C" + (str(o, "carrier") == null ? "NA" : str(o, "carrier"));
            groups.computeIfAbsent(key, k -> new ArrayList<>()).add(String.valueOf(o.get("orderNo")));
        }
        List<Map<String, Object>> merged = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : groups.entrySet()) {
            if (e.getValue().size() < 2) continue;
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("groupKey", e.getKey());
            g.put("orderCount", e.getValue().size());
            g.put("truncated", e.getValue().size() > maxOrders);
            g.put("orderNos", e.getValue().stream().limit(maxOrders).collect(Collectors.toList()));
            merged.add(g);
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("strategyCode", strategyCode);
        r.put("actionCode", action);
        r.put("ruleCode", str(rule, "ruleCode"));
        r.put("groups", merged);
        Map<String, Object> logged = logDecision(strategyCode, str(rule, "ruleCode"), action, "MERGE",
                null, lng(body, "warehouseId"), lng(body, "ownerId"), str(body, "requestId"),
                body, Map.of("groupCount", merged.size()), "按可配置 " + action + " 条件合并订单");
        r.put("decisionId", logged.get("decisionId"));
        return r;
    }

    // ==================== F-04 / F-05 订单拆分（单据层落点） ====================

    public Map<String, Object> orderSplit(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        String sourceOrderNo = str(body, "sourceOrderNo");
        if (!StringUtils.hasText(sourceOrderNo)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "sourceOrderNo 必填");
        }
        // rows() 归一化驼峰，后续 order.get("warehouseId"/"ownerId"/"id") 才取得到值
        List<Map<String, Object>> orderList = rows("SELECT * FROM wms_outbound_order WHERE order_no = ? AND deleted = 0", sourceOrderNo);
        if (orderList.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "来源出库单不存在");
        Map<String, Object> order = orderList.get(0);
        Long warehouseId = toLong(order.get("warehouseId"));
        Long ownerId = toLong(order.get("ownerId"));
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        String strategyCode = "ORDER_SPLIT";
        Map<String, Object> rule = resolveRule(strategyCode, warehouseId, ownerId, str(body, "carrier"));
        String action = str(body, "splitMode") == null ? str(rule, "actionCode") : str(body, "splitMode");
        if (!ACTIONS.get(strategyCode).contains(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "splitMode 必须为 " + ACTIONS.get(strategyCode));
        }
        List<Map<String, Object>> items = rows("""
                SELECT * FROM wms_outbound_order_item
                WHERE order_id = ? AND deleted = 0
                ORDER BY line_no, id
                """, toLong(order.get("id")));
        return idempotent(reqId, "V60_ORDER_SPLIT", () -> {
            String splitNo = nextNo("V60-SPLIT");
            List<Map<String, Object>> children = new ArrayList<>();
            int seq = 1;
            for (Map<String, Object> item : items) {
                BigDecimal qty = nz(item.get("orderQty"));
                if (qty.signum() <= 0) continue;
                List<SplitSlice> parts;
                if ("AVAILABLE".equals(action)) {
                    parts = splitByAvailable(warehouseId, ownerId, toLong(item.get("skuId")), qty);
                } else if ("EXPIRY".equals(action)) {
                    parts = splitByExpiry(warehouseId, ownerId, toLong(item.get("skuId")), qty);
                } else {
                    parts = splitByCarrier(qty);
                }
                for (SplitSlice part : parts) {
                    String childNo = sourceOrderNo + "-S" + String.format("%02d", seq++);
                    long id = IdWorker.getId();
                    jdbcTemplate.update("""
                            INSERT INTO wms_order_split_record
                              (id, split_no, source_order_no, source_order_id, warehouse_id, owner_id, split_mode,
                               strategy_code, rule_code, child_order_no, child_qty, carrier, reason,
                               request_id, create_by, create_time, update_by, update_time, deleted)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                            """, id, splitNo, sourceOrderNo, toLong(order.get("id")), warehouseId, ownerId,
                            action, strategyCode, str(rule, "ruleCode"), childNo, part.qty,
                            trimToNull(part.carrier), part.reason, trimToNull(reqId), operator(), operator());
                    Map<String, Object> c = new LinkedHashMap<>();
                    c.put("id", String.valueOf(id));
                    c.put("childOrderNo", childNo);
                    c.put("skuId", String.valueOf(item.get("skuId")));
                    c.put("childQty", plain(part.qty));
                    c.put("carrier", part.carrier);
                    c.put("reason", part.reason);
                    children.add(c);
                }
            }
            if (children.isEmpty()) {
                throw new BusinessException(BizCode.FIELD_READONLY, "来源出库单无可用拆分明细");
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("splitNo", splitNo);
            r.put("sourceOrderNo", sourceOrderNo);
            r.put("splitMode", action);
            r.put("ruleCode", str(rule, "ruleCode"));
            r.put("children", children);
            Map<String, Object> logged = logDecision(strategyCode, str(rule, "ruleCode"), action, "SPLIT",
                    sourceOrderNo, warehouseId, ownerId, reqId, body,
                    Map.of("splitNo", splitNo, "childCount", children.size()),
                    "按 " + action + " 规则拆分并记录子单，不动原出库单与库存");
            r.put("decisionId", logged.get("decisionId"));
            return r;
        });
    }

    public Map<String, Object> orderSplitPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "split_no", str(body, "splitNo"), false);
        appendText(where, args, "source_order_no", str(body, "sourceOrderNo"), true);
        appendText(where, args, "split_mode", str(body, "splitMode"), false);
        Long wh = lng(body, "warehouseId");
        if (wh != null) where.append(" AND warehouse_id = ? ");
        if (wh != null) args.add(wh);
        Long owner = lng(body, "ownerId");
        if (owner != null) where.append(" AND owner_id = ? ");
        if (owner != null) args.add(owner);
        appendOwnerScope(where, args, "owner_id");
        appendWarehouseScope(where, args, "warehouse_id");
        int total = count("SELECT COUNT(*) FROM wms_order_split_record " + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT * FROM wms_order_split_record " + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    // ==================== F-06 承运商选择 ====================

    public Map<String, Object> carrierSelect(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        BigDecimal qty = dec(body, "qty") == null ? BigDecimal.ONE : dec(body, "qty");
        if (qty.signum() <= 0) throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        if (warehouseId != null) warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        if (ownerId != null) ownerScopeGuard.assertQueryAllowed(ownerId);
        Map<String, Object> rule = resolveRule("CARRIER_SELECT", warehouseId, ownerId, str(body, "carrier"));
        String action = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
        if (!ACTIONS.get("CARRIER_SELECT").contains(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "承运商 actionCode 必须为 " + ACTIONS.get("CARRIER_SELECT"));
        }
        List<Map<String, Object>> carriers = rows("""
                SELECT id, carrier_code, carrier_name, service_level, status
                FROM wms_carrier WHERE deleted = 0 AND status = 1 ORDER BY id
                """);
        if (carriers.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "无启用承运商可选");
        List<Map<String, Object>> ranked = new ArrayList<>();
        for (Map<String, Object> c : carriers) {
            BigDecimal cost = tierAmount(601001L, qty, "TIERED_PROGRESSIVE");
            int speed = "SAME_DAY".equals(c.get("serviceLevel")) ? 3
                    : "EXPRESS".equals(c.get("serviceLevel")) ? 2 : 1;
            Map<String, Object> item = new LinkedHashMap<>(c);
            item.put("estimatedCost", plain(cost));
            item.put("speedScore", speed);
            item.put("rankScore", "FASTEST".equals(action) ? -speed
                    : "BALANCED".equals(action) ? cost.multiply(BigDecimal.valueOf(10)).subtract(BigDecimal.valueOf(speed)).doubleValue()
                    : cost.doubleValue());
            ranked.add(item);
        }
        Comparator<Map<String, Object>> cmp = Comparator
                .comparingDouble((Map<String, Object> m) -> ((Number) m.get("rankScore")).doubleValue())
                .thenComparing(m -> String.valueOf(m.get("carrierCode")));
        ranked.sort(cmp);
        Map<String, Object> best = ranked.get(0);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("strategyCode", "CARRIER_SELECT");
        r.put("actionCode", action);
        r.put("ruleCode", str(rule, "ruleCode"));
        r.put("carrierCode", best.get("carrierCode"));
        r.put("carrierName", best.get("carrierName"));
        r.put("serviceLevel", best.get("serviceLevel"));
        r.put("estimatedCost", best.get("estimatedCost"));
        r.put("candidates", ranked);
        Map<String, Object> logged = logDecision("CARRIER_SELECT", str(rule, "ruleCode"), action, "CARRIER",
                str(body, "orderNo"), warehouseId, ownerId, str(body, "requestId"), body,
                Map.of("carrierCode", best.get("carrierCode") == null ? "" : String.valueOf(best.get("carrierCode"))),
                "基于 V5.2 承运商档案与计费规则按 " + action + " 选择承运商");
        r.put("decisionId", logged.get("decisionId"));
        return r;
    }

    // ==================== F-07 库位分配（ABC 分区与温层隔离） ====================

    public Map<String, Object> locationAssign(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        String tempZone = str(body, "tempZone");
        if (warehouseId == null || !StringUtils.hasText(tempZone)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/tempZone 必填");
        }
        warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        if (ownerId != null) ownerScopeGuard.assertQueryAllowed(ownerId);
        Map<String, Object> rule = resolveRule("LOCATION_ASSIGN", warehouseId, ownerId, null);
        String action = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
        if (!ACTIONS.get("LOCATION_ASSIGN").contains(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "库位 actionCode 必须为 " + ACTIONS.get("LOCATION_ASSIGN"));
        }
        String abcZone = str(body, "abcZone") == null ? strJson(str(rule, "actionJson"), "abcZone") : str(body, "abcZone");
        List<Map<String, Object>> all = rows("""
                SELECT id, location_code, warehouse_id, zone_id, row_no, col_no, temp_zone, status
                FROM wms_location WHERE warehouse_id = ? AND deleted = 0 AND status = 1 ORDER BY id
                """, warehouseId);
        List<Map<String, Object>> sameTemp = all.stream()
                .filter(l -> tempZone.equals(l.get("tempZone"))).collect(Collectors.toList());
        if (sameTemp.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "温层隔离冲突：仓库无 " + tempZone + " 温层可用库位");
        }
        List<Map<String, Object>> candidates = sameTemp.stream()
                .filter(l -> !StringUtils.hasText(abcZone) || String.valueOf(l.get("locationCode")).startsWith(abcZone))
                .collect(Collectors.toList());
        if (candidates.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "ABC 分区 " + abcZone + " 内无匹配温层库位");
        }
        candidates.sort(Comparator.comparing(l -> String.valueOf(l.get("locationCode"))));
        Map<String, Object> best = candidates.get(0);
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("strategyCode", "LOCATION_ASSIGN");
        r.put("actionCode", action);
        r.put("ruleCode", str(rule, "ruleCode"));
        r.put("tempZone", tempZone);
        r.put("abcZone", abcZone);
        r.put("locationId", String.valueOf(best.get("id")));
        r.put("locationCode", best.get("locationCode"));
        r.put("candidateCount", candidates.size());
        Map<String, Object> logged = logDecision("LOCATION_ASSIGN", str(rule, "ruleCode"), action, "LOCATION",
                str(body, "orderNo"), warehouseId, ownerId, str(body, "requestId"), body,
                Map.of("locationCode", String.valueOf(best.get("locationCode"))),
                "按 " + action + " 分配 " + tempZone + " 温层 / " + (abcZone == null ? "不限" : abcZone) + " 分区库位");
        r.put("decisionId", logged.get("decisionId"));
        return r;
    }

    // ==================== F-08 补货策略执行侧（生成任务，不自动执行） ====================

    public Map<String, Object> replenishPlan(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        Long warehouseId = lng(body, "warehouseId");
        Long ownerId = lng(body, "ownerId");
        Long skuId = lng(body, "skuId");
        Long fromLocationId = lng(body, "fromLocationId");
        Long toLocationId = lng(body, "toLocationId");
        BigDecimal currentQty = dec(body, "currentQty");
        if (warehouseId == null || ownerId == null || skuId == null || fromLocationId == null
                || toLocationId == null || currentQty == null || currentQty.signum() < 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "warehouseId/ownerId/skuId/fromLocationId/toLocationId/currentQty 必填");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        warehouseScopeGuard.assertWriteWarehouse(warehouseId);
        requireLocationInWarehouse(fromLocationId, warehouseId);
        requireLocationInWarehouse(toLocationId, warehouseId);
        return idempotent(reqId, "V60_REPLENISH_PLAN", () -> {
            Map<String, Object> rule = resolveRule("REPLENISH_RULE", warehouseId, ownerId, null);
            String action = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
            if (!ACTIONS.get("REPLENISH_RULE").contains(action)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "补货 actionCode 必须为 " + ACTIONS.get("REPLENISH_RULE"));
            }
            BigDecimal threshold;
            if ("ORDER_POINT".equals(action)) {
                BigDecimal point = decJson(str(rule, "actionJson"), "orderPoint", BigDecimal.TEN);
                threshold = point.add(decJson(str(rule, "actionJson"), "safetyQty", BigDecimal.ZERO));
            } else {
                threshold = decJson(str(rule, "actionJson"), "minQty", BigDecimal.TEN);
            }
            BigDecimal planQty = threshold.subtract(currentQty).setScale(3, RoundingMode.HALF_UP);
            if (planQty.signum() <= 0) {
                throw new BusinessException(BizCode.FIELD_READONLY, "当前库存高于策略阈值，无需生成补货任务");
            }
            String taskNo = nextNo("V60-RPL");
            long id = IdWorker.getId();
            jdbcTemplate.update("""
                    INSERT INTO wms_replenish_task
                      (id, task_no, owner_id, warehouse_id, sku_id, batch_no, from_location_id, to_location_id,
                       plan_qty, moved_qty, status, source, request_id, remark,
                       create_by, create_time, update_by, update_time, deleted)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0, 'CREATED', 'STRATEGY', ?, ?, ?, NOW(), ?, NOW(), 0)
                    """, id, taskNo, ownerId, warehouseId, skuId,
                    str(body, "batchNo") == null ? "" : str(body, "batchNo"),
                    fromLocationId, toLocationId, planQty, trimToNull(reqId),
                    "V6.0 " + action + " 策略生成；不自动执行", operator(), operator());
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(id));
            r.put("taskNo", taskNo);
            r.put("planQty", plain(planQty));
            r.put("threshold", plain(threshold));
            r.put("status", "CREATED");
            r.put("autoExecute", false);
            Map<String, Object> logged = logDecision("REPLENISH_RULE", str(rule, "ruleCode"), action, "REPLENISH",
                    taskNo, warehouseId, ownerId, reqId, body, r,
                    "按 " + action + " 策略生成补货任务，仍不自动执行");
            r.put("decisionId", logged.get("decisionId"));
            return r;
        });
    }

    // ==================== F-10 任务优先级规则 ====================

    public Map<String, Object> priorityPlan(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        Map<String, Object> rule = resolveRule("TASK_PRIORITY", warehouseId, lng(body, "ownerId"), null);
        String action = str(body, "actionCode") == null ? str(rule, "actionCode") : str(body, "actionCode");
        if (!ACTIONS.get("TASK_PRIORITY").contains(action)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "优先级 actionCode 必须为 " + ACTIONS.get("TASK_PRIORITY"));
        }
        BigDecimal amount = dec(body, "amount") == null ? BigDecimal.ZERO : dec(body, "amount");
        long daysOld = lng(body, "daysOld") == null ? 0L : lng(body, "daysOld");
        long urgentThreshold = longJson(str(rule, "actionJson"), "urgentThreshold", 80L);
        int priority;
        String reason;
        if ("FIFO_BY_CREATE".equals(action)) {
            priority = (int) Math.max(1, 50 - Math.min(49, daysOld));
            reason = "下单越久优先级越高（滞留 " + daysOld + " 天）";
        } else if ("EXPIRY_FIRST".equals(action)) {
            priority = (int) Math.max(1, 70 - Math.min(69, daysOld));
            reason = "临期顺序优先（滞留 " + daysOld + " 天）";
        } else {
            priority = amount.compareTo(BigDecimal.valueOf(urgentThreshold)) >= 0 ? 90 : 10;
            reason = amount.compareTo(BigDecimal.valueOf(urgentThreshold)) >= 0
                    ? "订单金额达到加急阈值 " + urgentThreshold : "常规优先级";
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("strategyCode", "TASK_PRIORITY");
        r.put("actionCode", action);
        r.put("ruleCode", str(rule, "ruleCode"));
        r.put("orderNo", str(body, "orderNo"));
        r.put("suggestedPriority", priority);
        r.put("reason", reason);
        r.put("overrideManual", false);
        Map<String, Object> logged = logDecision("TASK_PRIORITY", str(rule, "ruleCode"), action, "PRIORITY",
                str(body, "orderNo"), warehouseId, lng(body, "ownerId"), str(body, "requestId"), body, r, reason);
        r.put("decisionId", logged.get("decisionId"));
        return r;
    }

    // ==================== F-12 阶梯计费（列转行，与 wms_billing_rule 共用） ====================

    public Map<String, Object> billingTierPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (lng(body, "ruleId") != null) {
            where.append(" AND rule_id = ? ");
            args.add(lng(body, "ruleId"));
        }
        appendText(where, args, "fee_type", str(body, "feeType"), false);
        if (lng(body, "ownerId") != null) {
            where.append(" AND (owner_id = 0 OR owner_id = ?) ");
            args.add(lng(body, "ownerId"));
        }
        appendOwnerScope(where, args, "owner_id");
        int total = count("SELECT COUNT(*) FROM wms_billing_tier " + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> recs = rows("SELECT * FROM wms_billing_tier " + where + " ORDER BY rule_id, min_qty LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    public Map<String, Object> billingTierSave(Map<String, Object> body) {
        String reqId = str(body, "requestId");
        Long ruleId = lng(body, "ruleId");
        String feeType = str(body, "feeType");
        BigDecimal minQty = dec(body, "minQty");
        BigDecimal maxQty = dec(body, "maxQty");
        BigDecimal unitPrice = dec(body, "unitPrice");
        if (ruleId == null || !StringUtils.hasText(feeType) || minQty == null || unitPrice == null
                || minQty.signum() < 0 || unitPrice.signum() < 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ruleId/feeType/minQty(>=0)/unitPrice(>=0) 必填");
        }
        if (maxQty != null && maxQty.compareTo(minQty) < 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "maxQty 不得小于 minQty");
        }
        Map<String, Object> billingRule = one("SELECT * FROM wms_billing_rule WHERE id = ? AND deleted = 0", ruleId);
        if (billingRule == null) throw new BusinessException(BizCode.FIELD_READONLY, "关联计费规则不存在");
        long ownerId = lng(body, "ownerId") == null ? 0L : lng(body, "ownerId");
        if (ownerId != 0) ownerScopeGuard.assertOwnerAllowed(ownerId);
        String calcMode = str(body, "calcMode") == null ? "TIERED_PROGRESSIVE" : str(body, "calcMode");
        if (!ACTIONS.get("BILLING_TIER").contains(calcMode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "阶梯 calcMode 必须为 " + ACTIONS.get("BILLING_TIER"));
        }
        Long tierId = lng(body, "id");
        return idempotent(reqId, "V60_BILLING_TIER_SAVE", () -> {
            // 区间重叠校验（同规则内按 min/max 判断）
            List<Map<String, Object>> existing = rows("SELECT * FROM wms_billing_tier WHERE rule_id = ? AND deleted = 0", ruleId);
            for (Map<String, Object> t : existing) {
                if (tierId != null && String.valueOf(t.get("id")).equals(String.valueOf(tierId))) continue;
                BigDecimal lo = nz(t.get("minQty"));
                BigDecimal hi = t.get("maxQty") == null ? null : nz(t.get("maxQty"));
                // 半开区间 [minQty, maxQty) 不重叠：新区间完全在旧区间左侧或右侧
                boolean disjoint = maxQty != null && maxQty.compareTo(lo) <= 0
                        || hi != null && minQty.compareTo(hi) >= 0;
                if (!disjoint) throw new BusinessException(BizCode.FIELD_READONLY, "阶梯区间与已有区间重叠");
            }
            long targetId;
            if (tierId != null) {
                targetId = tierId;
                int n = update("""
                        UPDATE wms_billing_tier
                        SET min_qty = ?, max_qty = ?, unit_price = ?, calc_mode = ?, enabled = ?, remark = ?,
                            update_by = ?, update_time = NOW()
                        WHERE id = ? AND deleted = 0
                        """, minQty, maxQty, unitPrice, calcMode,
                        lng(body, "enabled") == null ? 1 : lng(body, "enabled").intValue(),
                        str(body, "remark"), operator(), targetId);
                if (n != 1) throw new BusinessException(BizCode.FIELD_READONLY, "阶梯区间不存在");
            } else {
                targetId = IdWorker.getId();
                jdbcTemplate.update("""
                        INSERT INTO wms_billing_tier
                          (id, rule_id, owner_id, fee_type, min_qty, max_qty, unit_price, calc_mode,
                           enabled, remark, create_by, create_time, update_by, update_time, deleted)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW(), ?, NOW(), 0)
                        """, targetId, ruleId, ownerId, feeType, minQty, maxQty, unitPrice, calcMode,
                        lng(body, "enabled") == null ? 1 : lng(body, "enabled").intValue(),
                        str(body, "remark"), operator(), operator());
            }
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("id", String.valueOf(targetId));
            r.put("ruleId", String.valueOf(ruleId));
            r.put("minQty", plain(minQty));
            r.put("maxQty", maxQty == null ? null : plain(maxQty));
            r.put("unitPrice", unitPrice.setScale(4, RoundingMode.HALF_UP).toPlainString());
            logDecision("BILLING_TIER", "TIER-STEP", calcMode, "BILLING", String.valueOf(targetId),
                    lng(body, "warehouseId"), ownerId, reqId, body, r, "列转行保存阶梯计费区间，零 DDL");
            return r;
        });
    }

    public Map<String, Object> billingTierCalc(Map<String, Object> body) {
        Long ruleId = lng(body, "ruleId") == null ? 601001L : lng(body, "ruleId");
        BigDecimal qty = dec(body, "qty");
        if (qty == null || qty.signum() <= 0) throw new BusinessException(BizCode.BIZ_FAIL, "qty 必须大于 0");
        Map<String, Object> rule = resolveRule("BILLING_TIER", lng(body, "warehouseId"), lng(body, "ownerId"), null);
        String calcMode = str(body, "calcMode") == null ? str(rule, "actionCode") : str(body, "calcMode");
        if (!ACTIONS.get("BILLING_TIER").contains(calcMode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "阶梯 calcMode 必须为 " + ACTIONS.get("BILLING_TIER"));
        }
        Map<String, Object> result = tierDetail(ruleId, qty, calcMode);
        Map<String, Object> r = new LinkedHashMap<>(result);
        r.put("strategyCode", "BILLING_TIER");
        r.put("ruleCode", str(rule, "ruleCode"));
        r.put("actionCode", calcMode);
        Map<String, Object> logged = logDecision("BILLING_TIER", str(rule, "ruleCode"), calcMode, "BILLING",
                str(body, "orderNo"), lng(body, "warehouseId"), lng(body, "ownerId"), str(body, "requestId"),
                body, Map.of("amount", String.valueOf(r.get("amount"))),
                "按 " + calcMode + " 逐区间累进计算阶梯计费");
        r.put("decisionId", logged.get("decisionId"));
        return r;
    }

    // ==================== 决策留痕（只追加，无 deleted） ====================

    public Map<String, Object> decisionPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "strategy_code", str(body, "strategyCode"), false);
        appendText(where, args, "biz_type", str(body, "bizType"), false);
        appendText(where, args, "biz_no", str(body, "bizNo"), true);
        appendText(where, args, "request_id", str(body, "requestId"), false);
        Long wh = lng(body, "warehouseId");
        if (wh != null) where.append(" AND warehouse_id = ? ");
        if (wh != null) args.add(wh);
        Long owner = lng(body, "ownerId");
        if (owner != null) where.append(" AND owner_id = ? ");
        if (owner != null) args.add(owner);
        appendOwnerScope(where, args, "owner_id");
        appendWarehouseScope(where, args, "warehouse_id");
        int total = count("SELECT COUNT(*) FROM wms_strategy_decision_log " + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        // 只追加表：不带 deleted = 0
        List<Map<String, Object>> recs = rows("SELECT * FROM wms_strategy_decision_log " + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                pageArgs.toArray());
        return pageResult(total, pageNum(body), pageSize(body), recs);
    }

    public Map<String, Object> decisionDetail(Map<String, Object> body) {
        Long id = lng(body, "id");
        if (id == null) throw new BusinessException(BizCode.BIZ_FAIL, "id 必填");
        // rows() 会把蛇形列归一化为驼峰，与前端 decision.vue 的 bizNo/actionCode 绑定一致
        List<Map<String, Object>> list = rows("SELECT * FROM wms_strategy_decision_log WHERE id = ?", id);
        if (list.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "决策日志不存在");
        return list.get(0);
    }

    // ==================== 内部：规则解析、候选排序、留痕 ====================

    private Map<String, Object> resolveRule(String strategyCode, Long warehouseId, Long ownerId, String carrier) {
        requireStrategyDef(strategyCode);
        Map<String, Object> def = rows("SELECT * FROM wms_strategy_def WHERE strategy_code = ? AND deleted = 0", strategyCode).get(0);
        String defaultAction = str(def, "defaultAction");
        List<Map<String, Object>> rules = rows("""
                SELECT * FROM wms_strategy_rule
                WHERE strategy_code = ? AND enabled = 1 AND deleted = 0
                ORDER BY priority ASC, id ASC
                """, strategyCode);
        Map<String, Object> matched = null;
        int bestScope = -1;
        for (Map<String, Object> r : rules) {
            long wh = toLong(r.get("scopeWarehouseId")) == null ? 0L : toLong(r.get("scopeWarehouseId"));
            long ow = toLong(r.get("scopeOwnerId")) == null ? 0L : toLong(r.get("scopeOwnerId"));
            if (wh != 0 && (warehouseId == null || wh != warehouseId)) continue;
            if (ow != 0 && (ownerId == null || ow != ownerId)) continue;
            if (!matchJson(str(r, "matchJson"), carrier)) continue;
            int scope = (wh != 0 ? 2 : 0) + (ow != 0 ? 1 : 0);
            if (scope > bestScope) {
                bestScope = scope;
                matched = r;
            }
        }
        if (matched != null) {
            Map<String, Object> out = new LinkedHashMap<>(matched);
            out.put("source", "RULE");
            return out;
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("strategyCode", strategyCode);
        fallback.put("ruleCode", "DEFAULT");
        fallback.put("ruleName", "内置默认策略");
        fallback.put("actionCode", defaultAction);
        fallback.put("actionJson", null);
        fallback.put("source", "DEFAULT");
        fallback.put("reason", "无命中规则，回退策略目录默认动作 " + defaultAction);
        return fallback;
    }

    private Map<String, Object> effectiveView(String strategyCode, Map<String, Object> rule) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("strategyCode", strategyCode);
        out.put("ruleCode", str(rule, "ruleCode"));
        out.put("ruleName", str(rule, "ruleName"));
        out.put("actionCode", str(rule, "actionCode"));
        out.put("actionJson", rule.get("actionJson"));
        out.put("priority", rule.get("priority"));
        out.put("source", str(rule, "source"));
        return out;
    }

    private void requireStrategyDef(String strategyCode) {
        if (!ACTIONS.containsKey(strategyCode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "未知策略编码：" + strategyCode);
        }
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_strategy_def WHERE strategy_code = ? AND deleted = 0 AND enabled = 1",
                Integer.class, strategyCode);
        if (n == null || n == 0) throw new BusinessException(BizCode.FIELD_READONLY, "策略未启用：" + strategyCode);
    }

    private void requireStrategy(String strategyCode, String actionCode) {
        requireStrategyDef(strategyCode);
        if (!StringUtils.hasText(actionCode) || !ACTIONS.get(strategyCode).contains(actionCode)) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "actionCode 必须为 " + ACTIONS.get(strategyCode));
        }
    }

    /** 库存候选排序：FEFO 与既有 WmsInventoryMapper.selectAvailableForFefo 排序键一致。 */
    private List<Map<String, Object>> candidates(Long warehouseId, Long ownerId, Long skuId, String actionCode) {
        List<Map<String, Object>> raw = rows("""
                SELECT id, warehouse_id, owner_id, sku_id, location_id, batch_no,
                       production_date, expiry_date, qty_on_hand, qty_allocated, qty_locked
                FROM wms_inventory.wms_inventory
                WHERE deleted = 0
                  AND warehouse_id = ?
                  AND owner_id     = ?
                  AND sku_id       = ?
                  AND (owner_type IS NULL OR owner_type <> 'CONSIGNMENT')
                  AND qty_on_hand - qty_allocated - qty_locked > 0
                """, warehouseId, ownerId, skuId);
        Comparator<Map<String, Object>> cmp;
        if ("FIFO".equals(actionCode)) {
            cmp = Comparator.comparing((Map<String, Object> m) -> m.get("productionDate") == null ? "9999-12-31" : String.valueOf(m.get("productionDate")))
                    .thenComparing(m -> String.valueOf(m.get("batchNo")))
                    .thenComparing(m -> toLong(m.get("id")));
        } else if ("NEAR_EXPIRY".equals(actionCode)) {
            cmp = Comparator.comparing((Map<String, Object> m) -> m.get("expiryDate") == null ? "9999-12-31" : String.valueOf(m.get("expiryDate")))
                    .thenComparing(m -> nz(m.get("qtyOnHand")))
                    .thenComparing(m -> toLong(m.get("id")));
        } else {
            // FEFO：效期近优先 → 无效期最后 → 批次号 → 库位号（与 selectAvailableForFefo 一致）
            cmp = Comparator.comparing((Map<String, Object> m) -> m.get("expiryDate") == null ? 1 : 0)
                    .thenComparing(m -> m.get("expiryDate") == null ? "9999-12-31" : String.valueOf(m.get("expiryDate")))
                    .thenComparing(m -> String.valueOf(m.get("batchNo")))
                    .thenComparing(m -> toLong(m.get("locationId")));
        }
        return raw.stream().sorted(cmp).collect(Collectors.toList());
    }

    private Map<String, Object> logDecision(String strategyCode, String ruleCode, String actionCode,
                                            String bizType, String bizNo, Long warehouseId, Long ownerId,
                                            String requestId, Object input, Object result, String reason) {
        long id = IdWorker.getId();
        jdbcTemplate.update("""
                INSERT INTO wms_strategy_decision_log
                  (id, strategy_code, rule_code, action_code, biz_type, biz_no, warehouse_id, owner_id,
                   request_id, input_json, result_json, reason, operator, operated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NOW())
                """, id, strategyCode, trimToNull(ruleCode), trimToNull(actionCode), bizType,
                trimToNull(bizNo), warehouseId, ownerId, trimToNull(requestId),
                truncate(json(input)), truncate(json(result)), trimToNull(reason), operator());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("decisionId", String.valueOf(id));
        out.put("strategyCode", strategyCode);
        out.put("ruleCode", ruleCode);
        out.put("actionCode", actionCode);
        return out;
    }

    // ==================== 内部：业务辅助 ====================

    private List<Map<String, Object>> queryOutboundOrders(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND status IN ('CREATED','ALLOCATED','PICKING') ");
        List<Object> args = new ArrayList<>();
        if (lng(body, "warehouseId") != null) {
            where.append(" AND warehouse_id = ? ");
            args.add(lng(body, "warehouseId"));
        }
        if (lng(body, "ownerId") != null) {
            where.append(" AND owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        appendOwnerScope(where, args, "owner_id");
        appendWarehouseScope(where, args, "warehouse_id");
        List<?> orderNos = body == null ? null : (body.get("orderNos") instanceof List<?> l ? l : null);
        if (orderNos != null && !orderNos.isEmpty()) {
            String ph = orderNos.stream().map(o -> "?").collect(Collectors.joining(","));
            where.append(" AND order_no IN (").append(ph).append(") ");
            args.addAll(orderNos.stream().map(String::valueOf).toList());
        }
        return rows("SELECT * FROM wms_outbound_order " + where + " ORDER BY id", args.toArray());
    }

    private Map<Long, Long> orderZoneMap(List<Map<String, Object>> orders) {
        Map<Long, Long> out = new LinkedHashMap<>();
        if (orders.isEmpty()) return out;
        Set<Long> orderIds = orders.stream().map(o -> toLong(o.get("id"))).collect(Collectors.toSet());
        String ph = orderIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        List<Map<String, Object>> allocs = rows("SELECT order_id, inventory_id FROM wms_inventory.wms_allocation WHERE deleted = 0 AND order_id IN (" + ph + ")");
        Set<Long> invIds = allocs.stream().map(a -> toLong(a.get("inventoryId"))).filter(java.util.Objects::nonNull)
                .collect(Collectors.toSet());
        if (invIds.isEmpty()) return out;
        String iph = invIds.stream().map(String::valueOf).collect(Collectors.joining(","));
        Map<Long, Long> invLoc = new LinkedHashMap<>();
        for (Map<String, Object> inv : rows("SELECT id, location_id FROM wms_inventory.wms_inventory WHERE id IN (" + iph + ")")) {
            invLoc.put(toLong(inv.get("id")), toLong(inv.get("locationId")));
        }
        Map<Long, Long> locZone = new LinkedHashMap<>();
        for (Map<String, Object> loc : rows("SELECT id, zone_id FROM wms_location WHERE deleted = 0")) {
            locZone.put(toLong(loc.get("id")), toLong(loc.get("zoneId")));
        }
        for (Map<String, Object> a : allocs) {
            Long zone = locZone.get(invLoc.get(toLong(a.get("inventoryId"))));
            if (zone != null) out.putIfAbsent(toLong(a.get("orderId")), zone);
        }
        return out;
    }

    private Map<String, Long> orderFirstSkuMap(List<Map<String, Object>> orders) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (orders.isEmpty()) return out;
        String ph = orders.stream().map(o -> String.valueOf(o.get("id"))).collect(Collectors.joining(","));
        for (Map<String, Object> item : rows("SELECT order_id, sku_id FROM wms_outbound_order_item WHERE deleted = 0 AND order_id IN (" + ph + ") ORDER BY line_no, id")) {
            out.putIfAbsent(String.valueOf(item.get("orderId")), toLong(item.get("skuId")));
        }
        return out;
    }

    private List<SplitSlice> splitByAvailable(Long wh, Long owner, Long skuId, BigDecimal qty) {
        List<SplitSlice> out = new ArrayList<>();
        BigDecimal remain = qty;
        for (Map<String, Object> inv : candidates(wh, owner, skuId, "FEFO")) {
            if (remain.signum() <= 0) break;
            BigDecimal avail = nz(inv.get("qtyOnHand")).subtract(nz(inv.get("qtyAllocated"))).subtract(nz(inv.get("qtyLocked")));
            BigDecimal take = avail.min(remain);
            if (take.signum() <= 0) continue;
            out.add(new SplitSlice(take, null, "可用量 " + plain(avail) + " / 批次 " + inv.get("batchNo")));
            remain = remain.subtract(take);
        }
        if (remain.signum() > 0) out.add(new SplitSlice(remain, null, "剩余无可用量部分单列子单"));
        return out;
    }

    private List<SplitSlice> splitByExpiry(Long wh, Long owner, Long skuId, BigDecimal qty) {
        Map<String, BigDecimal> byExpiry = new LinkedHashMap<>();
        BigDecimal remain = qty;
        for (Map<String, Object> inv : candidates(wh, owner, skuId, "FEFO")) {
            if (remain.signum() <= 0) break;
            BigDecimal avail = nz(inv.get("qtyOnHand")).subtract(nz(inv.get("qtyAllocated"))).subtract(nz(inv.get("qtyLocked")));
            String key = inv.get("expiryDate") == null ? "无生效期" : String.valueOf(inv.get("expiryDate"));
            BigDecimal take = avail.min(remain);
            if (take.signum() <= 0) continue;
            byExpiry.merge(key, take, BigDecimal::add);
            remain = remain.subtract(take);
        }
        if (remain.signum() > 0) byExpiry.merge("无可用批次", remain, BigDecimal::add);
        List<SplitSlice> out = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : byExpiry.entrySet()) {
            out.add(new SplitSlice(e.getValue(), null, "效期分组 " + e.getKey()));
        }
        return out;
    }

    private List<SplitSlice> splitByCarrier(BigDecimal qty) {
        List<Map<String, Object>> carriers = rows("SELECT carrier_code, carrier_name FROM wms_carrier WHERE deleted = 0 AND status = 1 ORDER BY id LIMIT 2");
        if (carriers.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "无启用承运商可拆分");
        int n = carriers.size();
        BigDecimal base = qty.divide(BigDecimal.valueOf(n), 3, RoundingMode.DOWN);
        BigDecimal remain = qty.subtract(base.multiply(BigDecimal.valueOf(n)));
        List<SplitSlice> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            BigDecimal part = base.add(i == 0 ? remain : BigDecimal.ZERO);
            out.add(new SplitSlice(part, String.valueOf(carriers.get(i).get("carrierCode")),
                    "按承运商 " + carriers.get(i).get("carrierName") + " 拆单"));
        }
        return out;
    }

    private PathResult buildPath(List<Map<String, Object>> locs, String action) {
        List<Map<String, Object>> sorted = new ArrayList<>(locs);
        if ("ZIGZAG".equals(action)) {
            sorted.sort(Comparator
                    .comparingInt((Map<String, Object> l) -> l.get("colNo") == null ? 0 : ((Number) l.get("colNo")).intValue())
                    .thenComparing(l -> l.get("rowNo") == null ? 0 : ((Number) l.get("rowNo")).intValue()));
        } else if ("SHORTEST".equals(action)) {
            sorted.sort(Comparator.comparingDouble((Map<String, Object> l) ->
                    (l.get("rowNo") == null ? 0 : ((Number) l.get("rowNo")).doubleValue())
                            + (l.get("colNo") == null ? 0 : ((Number) l.get("colNo")).doubleValue())));
        } else {
            // SNAKE：按排升序，奇排按列降序
            sorted.sort(Comparator
                    .comparingInt((Map<String, Object> l) -> l.get("rowNo") == null ? 0 : ((Number) l.get("rowNo")).intValue())
                    .thenComparing(l -> {
                        int row = l.get("rowNo") == null ? 0 : ((Number) l.get("rowNo")).intValue();
                        int col = l.get("colNo") == null ? 0 : ((Number) l.get("colNo")).intValue();
                        return row % 2 == 1 ? -col : col;
                    }));
        }
        List<String> codes = sorted.stream().map(l -> String.valueOf(l.get("locationCode"))).collect(Collectors.toList());
        List<String> ids = sorted.stream().map(l -> String.valueOf(l.get("id"))).collect(Collectors.toList());
        double distance = 0;
        for (int i = 1; i < sorted.size(); i++) {
            Map<String, Object> a = sorted.get(i - 1), b = sorted.get(i);
            int r1 = a.get("rowNo") == null ? 0 : ((Number) a.get("rowNo")).intValue();
            int c1 = a.get("colNo") == null ? 0 : ((Number) a.get("colNo")).intValue();
            int r2 = b.get("rowNo") == null ? 0 : ((Number) b.get("rowNo")).intValue();
            int c2 = b.get("colNo") == null ? 0 : ((Number) b.get("colNo")).intValue();
            distance += Math.abs(r1 - r2) * 5.0 + Math.abs(c1 - c2) * 3.0;
        }
        return new PathResult(String.join(" > ", codes), String.join(",", ids),
                BigDecimal.valueOf(distance).setScale(2, RoundingMode.HALF_UP));
    }

    private Map<String, Object> tierDetail(Long ruleId, BigDecimal qty, String calcMode) {
        List<Map<String, Object>> tiers = rows("""
                SELECT * FROM wms_billing_tier
                WHERE rule_id = ? AND enabled = 1 AND deleted = 0
                ORDER BY min_qty ASC
                """, ruleId);
        if (tiers.isEmpty()) throw new BusinessException(BizCode.FIELD_READONLY, "计费规则无启用阶梯区间");
        BigDecimal amount = BigDecimal.ZERO;
        List<Map<String, Object>> segments = new ArrayList<>();
        BigDecimal effectivePrice = BigDecimal.ZERO;
        // 半开区间 [minQty, maxQty)；TIERED_FLAT 取 qty 所落档位的单价整单计费
        Map<String, Object> flatTier = null;
        for (Map<String, Object> t : tiers) {
            BigDecimal lo = nz(t.get("minQty"));
            BigDecimal hi = t.get("maxQty") == null ? null : nz(t.get("maxQty"));
            BigDecimal price = nz(t.get("unitPrice"));
            if (qty.compareTo(lo) < 0) continue;
            if (hi == null || qty.compareTo(hi) < 0) flatTier = t;
            if ("TIERED_FLAT".equals(calcMode)) continue;
            BigDecimal upper = hi == null ? qty : qty.min(hi);
            BigDecimal partQty = upper.subtract(lo);
            if (partQty.signum() <= 0) continue;
            effectivePrice = price;
            BigDecimal partAmount = partQty.multiply(price).setScale(2, RoundingMode.HALF_UP);
            amount = amount.add(partAmount);
            segments.add(Map.of("minQty", plain(lo), "maxQty", hi == null ? "无上限" : plain(hi),
                    "unitPrice", price.toPlainString(), "qty", plain(partQty), "amount", plain(partAmount)));
        }
        if ("TIERED_FLAT".equals(calcMode)) {
            if (flatTier == null) throw new BusinessException(BizCode.FIELD_READONLY, "计费数量未落入任何启用阶梯区间");
            BigDecimal price = nz(flatTier.get("unitPrice"));
            effectivePrice = price;
            amount = qty.multiply(price).setScale(2, RoundingMode.HALF_UP);
            BigDecimal lo = nz(flatTier.get("minQty"));
            BigDecimal hi = flatTier.get("maxQty") == null ? null : nz(flatTier.get("maxQty"));
            segments.add(Map.of("minQty", plain(lo), "maxQty", hi == null ? "无上限" : plain(hi),
                    "unitPrice", price.toPlainString(), "qty", plain(qty), "amount", plain(amount)));
        }
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("ruleId", String.valueOf(ruleId));
        r.put("qty", plain(qty));
        r.put("amount", amount.setScale(2, RoundingMode.HALF_UP).toPlainString());
        r.put("unitPrice", effectivePrice.toPlainString());
        r.put("segments", segments);
        return r;
    }

    private BigDecimal tierAmount(Long ruleId, BigDecimal qty, String calcMode) {
        return new BigDecimal(String.valueOf(tierDetail(ruleId, qty, calcMode).get("amount")));
    }

    private boolean matchJson(String json, String carrier) {
        if (!StringUtils.hasText(json)) return true;
        Map<String, Object> m = parseMap(json);
        if (m.isEmpty()) return true;
        Object expected = m.get("carrier");
        if (expected == null) return true;
        return String.valueOf(expected).equals(carrier == null ? "" : carrier);
    }

    private void requireLocationInWarehouse(Long locationId, Long warehouseId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_location WHERE id = ? AND warehouse_id = ? AND deleted = 0",
                Integer.class, locationId, warehouseId);
        if (n == null || n == 0) throw new BusinessException(BizCode.BIZ_FAIL, "库位 " + locationId + " 不属于仓库 " + warehouseId);
    }

    private void appendOwnerScope(StringBuilder where, List<Object> args, String col) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) return;
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND (").append(col).append(" = 0 OR ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
    }

    private void appendOwnerScope(StringBuilder where, String col, boolean exact) {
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
        where.append(" AND (").append(col).append(" = 0 OR ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(")) ");
    }

    private void appendWarehouseScope(StringBuilder where, String col, boolean exact) {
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

    private <T> T idempotent(String requestId, String action, Supplier<Map<String, Object>> body) {
        Map<String, Object> replay = StringUtils.hasText(requestId)
                ? idempotentService.beginOrReplay(requestId.trim(), action, "") : null;
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>(replay);
            out.put("replayed", true);
            @SuppressWarnings("unchecked")
            T r = (T) out;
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

    private String jsonArg(Map<String, Object> body, String objKey, String strKey) {
        Object v = body.get(objKey);
        if (v != null) return json(v);
        String s = str(body, strKey);
        return s == null ? null : s;
    }

    private static String json(Object o) {
        if (o == null) return null;
        if (o instanceof String s) return s;
        try {
            return MAPPER.writeValueAsString(o);
        } catch (Exception e) {
            return String.valueOf(o);
        }
    }

    private static String truncate(String s) {
        if (s == null) return null;
        return s.length() <= 1000 ? s : s.substring(0, 1000);
    }

    private static Map<String, Object> parseMap(String json) {
        if (!StringUtils.hasText(json)) return Map.of();
        try {
            return MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    private static String strJson(String json, String key) {
        Object v = parseMap(json).get(key);
        return v == null ? null : String.valueOf(v);
    }

    private static int intJson(String json, String key, int fallback) {
        Object v = parseMap(json).get(key);
        return v == null ? fallback : Integer.parseInt(String.valueOf(v));
    }

    private static long longJson(String json, String key, long fallback) {
        Object v = parseMap(json).get(key);
        return v == null ? fallback : Long.parseLong(String.valueOf(v));
    }

    private static BigDecimal decJson(String json, String key, BigDecimal fallback) {
        Object v = parseMap(json).get(key);
        return v == null ? fallback : new BigDecimal(String.valueOf(v));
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

    private static BigDecimal nz(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b;
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static String plain(BigDecimal v) {
        if (v == null) return "0";
        return v.stripTrailingZeros().toPlainString();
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

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1 : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) return 10;
        return Math.min(200, Math.max(1, Integer.parseInt(String.valueOf(v).trim())));
    }

    private static Map<String, Object> pageResult(int total, int pageNum, int pageSize, List<Map<String, Object>> records) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("pageNum", pageNum);
        out.put("pageSize", pageSize);
        out.put("records", records);
        return out;
    }

    private record SplitSlice(BigDecimal qty, String carrier, String reason) {}
    private record PathResult(String path, String locationIds, BigDecimal distance) {}
}
