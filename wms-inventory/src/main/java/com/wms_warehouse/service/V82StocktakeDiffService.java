package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.client.FlowClient;
import com.wms_warehouse.common.api.InventoryKey;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.util.QtyUtils;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * V8.2 盘点差异审核闭环。
 *
 * <p><b>闭环</b>：盘点明细差异 → 差异行（{@code wms_stocktake_diff}）→ 原因码（列转行字典
 * {@code wms_stocktake_diff_reason}）→ 提交审核（盘点专用 flow_code {@value #FLOW_CODE} 挂
 * {@code sys_flow_def}）→ 审核通过 → 生成盘点调整单（{@code wms_stocktake_adjust}）并按已审差异调整库存。
 *
 * <p><b>铁律（本类逐条落实）</b>
 * <ol>
 *   <li>库存数量只经 {@link InventoryCoreService}（ADJUST 流水 ref_no = 调整单号）；本类不写 qty_*；</li>
 *   <li>审批只改状态与原因码，不改数量：{@code diff/approve}、{@code diff/reject} 都不动库存；</li>
 *   <li>未审批通过不得生成调整单：{@code diff/adjust} 在存在未审差异时直接拒绝；</li>
 *   <li>差异数量/账面量/实盘量前后端只读：{@code diff_qty} 是生成列，本类 INSERT 不含该列；
 *       改写数量类字段的请求一律不接收（只有原因码/说明可写）；</li>
 *   <li>所有写端点 requestId 幂等，重放返回 {@code replayed=true}。</li>
 * </ol>
 *
 * <p><b>数据源</b>：本类不加 @DS / 不加 @Transactional（三张单据表在主库 wms_warehouse，
 * 内置审批流{{@code BuiltinFlowService}} 要直接 UPDATE 主库业务表并把审批流水写 sys_flow_task）；
 * 库存域读写统一经 {@link V82InvBridge}（方法级 {@code @DS("inv")}）。
 * 因此不存在跨库事务：顺序固定为「先校验 → 再解冻 → 再经 InventoryCoreService 调库存 → 最后落状态」，
 * 并用「差异行状态抢占 + 调整流水已存在的跨库幂等判据」防止重试重复调账（见 §8 交接要点）。
 */
@Service
public class V82StocktakeDiffService {

    /** 盘点专用审批流编码（对应 sys_flow_def 500082）。 */
    public static final String FLOW_CODE = "wms_stocktake_diff";
    /** 存在未审核差异时拒绝解冻/调整的业务错误码（HTTP 仍 200，看 body.code）。 */
    public static final int DIFF_UNREVIEWED = 40821;
    /** 与 V1.0 盘点冻结一致的锁类型。 */
    public static final String LOCK_TYPE = "STOCKTAKE";

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final String TXN_TYPE_ADJUST = "ADJUST";

    private static final Map<String, Map<String, Object>> DIFF_STATUS = Map.of(
            "NEW", Map.of("label", "待归类", "type", "info"),
            "REASONED", Map.of("label", "已归类待提交", "type", "warning"),
            "SUBMITTED", Map.of("label", "审核中", "type", "warning"),
            "APPROVED", Map.of("label", "审核通过待调整", "type", "success"),
            "ADJUSTED", Map.of("label", "已调整", "type", "success"),
            "REJECTED", Map.of("label", "已驳回", "type", "danger"),
            "VOID", Map.of("label", "已作废", "type", "info"));

    private static final Map<String, Map<String, Object>> APPROVAL_STATUS = Map.of(
            "0", Map.of("label", "草稿（未提交）", "type", "info"),
            "1", Map.of("label", "待审核", "type", "warning"),
            "2", Map.of("label", "审核通过", "type", "success"),
            "3", Map.of("label", "审核驳回", "type", "danger"));

    private static final Map<String, String> DIRECTIONS = Map.of(
            "PROFIT", "仅盘盈",
            "LOSS", "仅盘亏",
            "BOTH", "盘盈盘亏通用");

    /**
     * 差异行业务状态机（拒绝一切未列出的跃迁）：
     * NEW →(打原因码) REASONED →(提交) SUBMITTED →(通过) APPROVED →(生成调整单) ADJUSTED；
     * SUBMITTED →(驳回) REJECTED →(重新归类) REASONED；未提交行差异归零 → VOID。
     */
    private static final Map<String, List<String>> DIFF_TRANSITIONS = Map.of(
            "NEW", List.of("REASONED", "VOID"),
            "REASONED", List.of("REASONED", "SUBMITTED", "VOID"),
            "SUBMITTED", List.of("APPROVED", "REJECTED"),
            "APPROVED", List.of("ADJUSTED"),
            "REJECTED", List.of("REASONED", "VOID"),
            "ADJUSTED", List.of(),
            "VOID", List.of());

    private static final String CALIBER = "差异源=wms_inventory.wms_stocktake_item（counted_qty 非空且 diff_qty<>0），"
            + "diff_qty=counted_qty-system_qty（生成列，任何代码不可写）；差异先落 wms_stocktake_diff 挂原因码，"
            + "再经 sys_flow_def(flow_code=wms_stocktake_diff) 审批；只有 approval_status='2' 的行才进调整单，"
            + "调整单按行经 InventoryCoreService 写 ADJUST 流水（ref_no=调整单号）；驳回/未审行不动任何库存数量";

    private static final String REASON_CALIBER = "原因码字典列转行配置：新增原因码 = wms_stocktake_diff_reason 插一行，"
            + "零 DDL；diff_direction 限定适用方向（PROFIT 仅盘盈 / LOSS 仅盘亏 / BOTH 通用），停用原因码不影响历史差异行";

    private static final String ADJUST_CALIBER = "调整单仅在盘点单内不存在未审差异时生成；解冻先于调账（盘亏扣减条件含 qty_locked），"
            + "每条差异写一条 ADJUST 流水且 qty_after-qty_before=qty_change；驳回行计入 rejectedQty 但不改库存";

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private FlowClient flowClient;
    @Autowired
    private WmsIdempotentService idempotentService;
    @Autowired
    private InventoryCoreService inventoryCoreService;
    @Autowired
    private V82InvBridge invBridge;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    // ==================== F-00 元数据与审批流配置 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> enums = new LinkedHashMap<>();
        enums.put("diffStatuses", DIFF_STATUS);
        enums.put("approvalStatuses", APPROVAL_STATUS);
        enums.put("directions", DIRECTIONS);
        out.put("enums", enums);
        out.put("transitions", DIFF_TRANSITIONS);
        out.put("reasons", rows("SELECT * FROM wms_stocktake_diff_reason WHERE deleted = 0 ORDER BY sort_no, id"));
        Map<String, Object> flow = flowConfig();
        out.put("flow", flow);
        out.put("flowReady", Boolean.TRUE.equals(flow.get("configured")) && Boolean.TRUE.equals(flow.get("enabled")));
        List<Map<String, Object>> warehouses = rows(
                "SELECT id, warehouse_code, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id");
        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        if (allowedWhs != null) {
            warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        }
        out.put("warehouses", warehouses);
        out.put("caliber", CALIBER);
        out.put("reasonCaliber", REASON_CALIBER);
        out.put("adjustCaliber", ADJUST_CALIBER);
        out.put("currentUser", operator());
        out.put("version", "V8.2");
        out.put("inventoryWrites", 0);
        return out;
    }

    /** 审批流是否配置/启用（提交审核前的强校验依据，不得静默通过）。 */
    private Map<String, Object> flowConfig() {
        List<Map<String, Object>> defRows = jdbcTemplate.queryForList(
                "SELECT flow_code, flow_name, enabled FROM sys_flow_def WHERE flow_code = ? AND deleted = 0", FLOW_CODE);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("flowCode", FLOW_CODE);
        if (defRows.isEmpty()) {
            out.put("configured", false);
            out.put("enabled", false);
            out.put("flowName", null);
            out.put("message", "盘点差异审核流未配置（flow_code=" + FLOW_CODE + "）");
            return out;
        }
        Map<String, Object> r = defRows.get(0);
        boolean enabled = intOf(r.get("enabled"), 0) == 1;
        out.put("configured", true);
        out.put("enabled", enabled);
        out.put("flowName", r.get("flow_name"));
        out.put("message", enabled ? "审批流可用" : "盘点差异审核流已停用（flow_code=" + FLOW_CODE + "）");
        return out;
    }

    /** 审批流未配置/停用 → 明确中文错误，禁止「静默通过」。 */
    private void assertFlowReady() {
        Map<String, Object> cfg = flowConfig();
        if (!Boolean.TRUE.equals(cfg.get("configured"))) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "盘点差异审核流未配置（flow_code=" + FLOW_CODE + "），请先在「流程定义」中创建并启用该审核流后再提交审核");
        }
        if (!Boolean.TRUE.equals(cfg.get("enabled"))) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "盘点差异审核流已停用（flow_code=" + FLOW_CODE + "），请启用后再提交审核");
        }
    }

    // ==================== F-01 差异原因码字典（列转行配置，零 DDL） ====================

    public Map<String, Object> reasonPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        appendText(where, args, "reason_code", str(body, "reasonCode"), true);
        appendText(where, args, "reason_name", str(body, "reasonName"), true);
        appendText(where, args, "diff_direction", str(body, "diffDirection"), false);
        appendText(where, args, "category", str(body, "category"), false);
        if (lng(body, "enabled") != null) {
            where.append(" AND enabled = ? ");
            args.add(lng(body, "enabled"));
        }
        int total = count("SELECT COUNT(*) FROM wms_stocktake_diff_reason" + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT * FROM wms_stocktake_diff_reason" + where
                + " ORDER BY sort_no, id LIMIT ? OFFSET ?", pageArgs.toArray());
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("reasonCaliber", REASON_CALIBER);
        return out;
    }

    /** 新增/修改原因码（幂等；改配置不改历史差异行）。 */
    public Map<String, Object> reasonSave(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_REASON_SAVE", () -> {
            Map<String, Object> target = new LinkedHashMap<>();
            String code = str(body, "reasonCode");
            if (!StringUtils.hasText(code)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reasonCode 必填");
            }
            code = code.trim().toUpperCase();
            if (!code.matches("^[A-Z][A-Z0-9_]{1,31}$")) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reasonCode 只能是大写字母开头的大写字母/数字/下划线（2-32 位）");
            }
            String name = str(body, "reasonName");
            if (!StringUtils.hasText(name)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reasonName 必填");
            }
            String direction = str(body, "diffDirection");
            direction = StringUtils.hasText(direction) ? direction.trim().toUpperCase() : "BOTH";
            if (!DIRECTIONS.containsKey(direction)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "diffDirection 只能为 PROFIT / LOSS / BOTH");
            }
            int sortNo = intParam(body, "sortNo", 100, 0, 9999);
            int enabled = intParam(body, "enabled", 1, 0, 1);
            String category = str(body, "category");
            String remark = str(body, "remark");

            Long id = lng(body, "id");
            Map<String, Object> exists;
            if (id != null) {
                exists = one("SELECT * FROM wms_stocktake_diff_reason WHERE id = ? AND deleted = 0", id);
                if (exists == null) {
                    throw new BusinessException(BizCode.NOT_FOUND, "原因码不存在：" + id);
                }
            } else {
                exists = one("SELECT * FROM wms_stocktake_diff_reason WHERE reason_code = ? AND deleted = 0", code);
            }
            if (exists == null) {
                long newId = IdWorker.getId();
                update("INSERT INTO wms_stocktake_diff_reason (id, reason_code, reason_name, diff_direction, category, "
                                + "sort_no, enabled, remark, create_by, update_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                        newId, code, truncate(name, 64), direction, truncate(category, 32), sortNo, enabled,
                        truncate(remark, 255), userId(), userId());
                target.put("id", String.valueOf(newId));
                target.put("created", true);
            } else {
                update("UPDATE wms_stocktake_diff_reason SET reason_name = ?, diff_direction = ?, category = ?, "
                                + "sort_no = ?, enabled = ?, remark = ?, update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0",
                        truncate(name, 64), direction, truncate(category, 32), sortNo, enabled, truncate(remark, 255),
                        userId(), toLong(exists.get("id")));
                target.put("id", String.valueOf(exists.get("id")));
                target.put("created", false);
            }
            target.put("reasonCode", code);
            target.put("reasonName", name);
            target.put("diffDirection", direction);
            target.put("enabled", enabled);
            target.put("reasonCaliber", REASON_CALIBER);
            target.put("inventoryWrites", 0);
            return target;
        });
    }

    /** 启用/停用原因码（幂等；停用后不可再被新差异行选用）。 */
    public Map<String, Object> reasonToggle(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_REASON_TOGGLE", () -> {
            int enabled = intParam(body, "enabled", -1, -1, 1);
            if (enabled != 0 && enabled != 1) {
                throw new BusinessException(BizCode.BIZ_FAIL, "enabled 只能为 1（启用）或 0（停用）");
            }
            Map<String, Object> row;
            Long id = lng(body, "id");
            if (id != null) {
                row = one("SELECT * FROM wms_stocktake_diff_reason WHERE id = ? AND deleted = 0", id);
            } else {
                String code = str(body, "reasonCode");
                if (!StringUtils.hasText(code)) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "id 或 reasonCode 至少给一个");
                }
                row = one("SELECT * FROM wms_stocktake_diff_reason WHERE reason_code = ? AND deleted = 0",
                        code.trim().toUpperCase());
            }
            if (row == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "原因码不存在");
            }
            int n = update("UPDATE wms_stocktake_diff_reason SET enabled = ?, update_by = ?, update_time = NOW() "
                            + "WHERE id = ? AND deleted = 0 AND enabled <> ?",
                    enabled, userId(), toLong(row.get("id")), enabled);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", String.valueOf(row.get("id")));
            out.put("reasonCode", row.get("reasonCode"));
            out.put("enabled", enabled);
            out.put("changed", n == 1);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    // ==================== F-02 差异行生成（从盘点明细快照差异） ====================

    /** 按盘点单生成/刷新差异行：已提交或已审核的行不覆盖（快照不可被后续录数改写）。 */
    public Map<String, Object> diffSync(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_DIFF_SYNC", () -> {
            Long stocktakeId = lng(body, "stocktakeId");
            if (stocktakeId == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "stocktakeId 必填");
            }
            Map<String, Object> order = invBridge.stocktakeOrder(stocktakeId);
            if (order == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "盘点单不存在：" + stocktakeId);
            }
            Long warehouseId = toLong(order.get("warehouse_id"));
            warehouseScopeGuard.assertWriteWarehouse(warehouseId);
            String status = order.get("status") == null ? "" : String.valueOf(order.get("status"));
            if (!"FROZEN".equals(status)) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "只有已冻结（FROZEN）的盘点单可以生成差异行，当前状态：" + status);
            }
            String stocktakeNo = String.valueOf(order.get("stocktake_no"));

            Map<Long, Long> ownerByItem = new LinkedHashMap<>();
            for (Map<String, Object> r : invBridge.ownerOfInventories(stocktakeId)) {
                ownerByItem.put(toLong(r.get("item_id")), toLong(r.get("owner_id")));
            }
            List<Map<String, Object>> items = invBridge.diffItems(stocktakeId);
            Set<Long> itemIds = items.stream().map(i -> toLong(i.get("item_id"))).collect(Collectors.toSet());

            int created = 0;
            int skipped = 0;
            int voided = 0;
            for (Map<String, Object> item : items) {
                Long itemId = toLong(item.get("item_id"));
                Map<String, Object> exists = one(
                        "SELECT id, diff_status, approval_status FROM wms_stocktake_diff "
                                + "WHERE stocktake_id = ? AND item_id = ? AND deleted = 0", stocktakeId, itemId);
                if (exists != null) {
                    // 已进入审核流程的行不再刷新：差异数量是审核依据，改了等于改凭证
                    skipped++;
                    continue;
                }
                long id = IdWorker.getId();
                update("INSERT INTO wms_stocktake_diff (id, stocktake_id, stocktake_no, item_id, inventory_id, "
                                + "warehouse_id, owner_id, sku_id, location_id, batch_no, system_qty, counted_qty, "
                                + "diff_status, approval_status, caliber, create_by, update_by) "
                                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'NEW', '0', ?, ?, ?)",
                        id, stocktakeId, stocktakeNo, itemId, toLong(item.get("inventory_id")), warehouseId,
                        ownerByItem.get(itemId), toLong(item.get("sku_id")), toLong(item.get("location_id")),
                        item.get("batch_no") == null ? "" : String.valueOf(item.get("batch_no")),
                        numOf(item.get("system_qty")), numOf(item.get("counted_qty")), CALIBER,
                        userId(), userId());
                created++;
            }

            // 差异已归零（重新录数）且未进入审核的行作废，避免「历史差异」继续挡着解冻
            List<Map<String, Object>> stale = rows(
                    "SELECT id FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 "
                            + "AND diff_status IN ('NEW', 'REASONED') AND approval_status = '0'", stocktakeId);
            for (Map<String, Object> s : stale) {
                if (itemIds.contains(itemIdOfDiff(toLong(s.get("id"))))) {
                    continue;
                }
                voided += update("UPDATE wms_stocktake_diff SET diff_status = 'VOID', update_by = ?, update_time = NOW() "
                        + "WHERE id = ? AND diff_status IN ('NEW', 'REASONED') AND approval_status = '0'",
                        userId(), toLong(s.get("id")));
            }

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("stocktakeId", String.valueOf(stocktakeId));
            out.put("stocktakeNo", stocktakeNo);
            out.put("generatedCount", created);
            out.put("skippedCount", skipped);
            out.put("voidedCount", voided);
            out.put("openCount", count("SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 "
                    + "AND diff_status NOT IN ('VOID', 'ADJUSTED')", stocktakeId));
            out.put("caliber", CALIBER);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    private Long itemIdOfDiff(Long diffId) {
        Map<String, Object> row = one("SELECT item_id FROM wms_stocktake_diff WHERE id = ?", diffId);
        return row == null ? null : toLong(row.get("itemId"));
    }

    public Map<String, Object> diffPage(Map<String, Object> body) {
        Long warehouseId = lng(body, "warehouseId");
        if (warehouseId != null) {
            warehouseScopeGuard.assertQueryWarehouse(warehouseId);
        }
        StringBuilder where = new StringBuilder(" WHERE d.deleted = 0 ");
        List<Object> args = new ArrayList<>();
        if (lng(body, "stocktakeId") != null) {
            where.append(" AND d.stocktake_id = ? ");
            args.add(lng(body, "stocktakeId"));
        }
        appendText(where, args, "d.stocktake_no", str(body, "stocktakeNo"), true);
        appendText(where, args, "d.diff_status", str(body, "diffStatus"), false);
        appendText(where, args, "d.approval_status", str(body, "approvalStatus"), false);
        appendText(where, args, "d.reason_code", str(body, "reasonCode"), false);
        if (warehouseId != null) {
            where.append(" AND d.warehouse_id = ? ");
            args.add(warehouseId);
        }
        if (lng(body, "skuId") != null) {
            where.append(" AND d.sku_id = ? ");
            args.add(lng(body, "skuId"));
        }
        if (lng(body, "ownerId") != null) {
            ownerScopeGuard.assertQueryAllowed(lng(body, "ownerId"));
            where.append(" AND d.owner_id = ? ");
            args.add(lng(body, "ownerId"));
        }
        String direction = str(body, "direction");
        if ("PROFIT".equalsIgnoreCase(direction)) {
            where.append(" AND d.diff_qty > 0 ");
        } else if ("LOSS".equalsIgnoreCase(direction)) {
            where.append(" AND d.diff_qty < 0 ");
        }
        if ("Y".equalsIgnoreCase(str(body, "hasReason"))) {
            where.append(" AND d.reason_code IS NOT NULL ");
        } else if ("N".equalsIgnoreCase(str(body, "hasReason"))) {
            where.append(" AND d.reason_code IS NULL ");
        }
        appendWarehouseScope(where, "d.warehouse_id");
        appendOwnerScope(where, "d.owner_id");

        String base = " FROM wms_stocktake_diff d ";
        int total = count("SELECT COUNT(*) " + base + where, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(pageSize(body));
        pageArgs.add((pageNum(body) - 1) * pageSize(body));
        List<Map<String, Object>> records = rows("SELECT d.*, "
                + "(SELECT k.sku_code FROM wms_sku k WHERE k.id = d.sku_id) sku_code, "
                + "(SELECT k.sku_name FROM wms_sku k WHERE k.id = d.sku_id) sku_name, "
                + "(SELECT w.warehouse_name FROM wms_warehouse w WHERE w.id = d.warehouse_id) warehouse_name, "
                + "(SELECT l.location_code FROM wms_location l WHERE l.id = d.location_id) location_code, "
                + "(SELECT r.reason_name FROM wms_stocktake_diff_reason r WHERE r.reason_code = d.reason_code "
                + "   AND r.deleted = 0 LIMIT 1) reason_name "
                + base + where + " ORDER BY d.stocktake_id DESC, d.id ASC LIMIT ? OFFSET ?", pageArgs.toArray());
        Map<String, Object> out = pageResult(total, pageNum(body), pageSize(body), records);
        out.put("statusCount", diffStatusCount(where, args));
        out.put("caliber", CALIBER);
        out.put("inventoryWrites", 0);
        return out;
    }

    private Map<String, Object> diffStatusCount(StringBuilder where, List<Object> args) {
        List<Map<String, Object>> dist = rows("SELECT d.diff_status, d.approval_status, COUNT(*) AS cnt "
                + "FROM wms_stocktake_diff d " + where + " GROUP BY d.diff_status, d.approval_status", args.toArray());
        Map<String, Object> out = new LinkedHashMap<>();
        long diffStatus0 = 0;
        for (Map<String, Object> d : dist) {
            String key = String.valueOf(d.get("diffStatus"));
            long cnt = intOf(d.get("cnt"), 0);
            out.merge(key, cnt, (a, b) -> Long.parseLong(String.valueOf(a)) + Long.parseLong(String.valueOf(b)));
            if (!"VOID".equals(key) && !"ADJUSTED".equals(key)) {
                diffStatus0 += cnt;
            }
        }
        out.put("openTotal", diffStatus0);
        return out;
    }

    // ==================== F-03 打原因码（只改原因码与状态，不改数量） ====================

    public Map<String, Object> diffMarkReason(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_DIFF_REASON", () -> {
            List<Long> ids = diffIds(body);
            String reasonCode = str(body, "reasonCode");
            if (!StringUtils.hasText(reasonCode)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "reasonCode 必填（差异必须归类后才能提交审核）");
            }
            reasonCode = reasonCode.trim().toUpperCase();
            Map<String, Object> reason = one("SELECT * FROM wms_stocktake_diff_reason "
                    + "WHERE reason_code = ? AND deleted = 0", reasonCode);
            if (reason == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "原因码不存在：" + reasonCode
                        + "（新增原因码只需在原因码字典插一行，无需改表结构）");
            }
            if (intOf(reason.get("enabled"), 0) != 1) {
                throw new BusinessException(BizCode.BIZ_FAIL, "原因码已停用，不能用于新差异：" + reasonCode);
            }
            String direction = String.valueOf(reason.get("diffDirection"));
            String remark = truncate(str(body, "remark"), 255);
            int marked = 0;
            List<Map<String, Object>> touched = new ArrayList<>();
            for (Long id : ids) {
                Map<String, Object> diff = requireDiff(id);
                BigDecimal diffQty = numOf(diff.get("diffQty"));
                if ("PROFIT".equals(direction) && diffQty.signum() < 0) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "原因码 " + reasonCode
                            + " 只适用于盘盈，差异行 " + id + " 为盘亏");
                }
                if ("LOSS".equals(direction) && diffQty.signum() > 0) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "原因码 " + reasonCode
                            + " 只适用于盘亏，差异行 " + id + " 为盘盈");
                }
                String current = String.valueOf(diff.get("diffStatus"));
                assertDiffTransition(current, "REASONED");
                // 驳回行重新归类：审批状态退回草稿才能再次提交（用 approval_status 自身判定，不依赖 SET 求值顺序）
                int n = update("UPDATE wms_stocktake_diff SET reason_code = ?, reason_remark = ?, "
                                + "approval_status = CASE WHEN approval_status = '3' THEN '0' ELSE approval_status END, "
                                + "diff_status = 'REASONED', update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND approval_status IN ('0', '3') "
                                + "AND diff_status IN ('NEW', 'REASONED', 'REJECTED')",
                        reasonCode, remark, userId(), id);
                if (n != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "差异行 " + id + " 已进入审核流程，不能改原因码（当前状态：" + current + "）");
                }
                marked++;
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("diffId", String.valueOf(id));
                t.put("reasonCode", reasonCode);
                touched.add(t);
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("markedCount", marked);
            out.put("reasonCode", reasonCode);
            out.put("reasonName", reason.get("reasonName"));
            out.put("rows", touched);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    // ==================== F-04 提交审核（挂 sys_flow_def） ====================

    public Map<String, Object> diffSubmit(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_DIFF_SUBMIT", () -> {
            // 审批流未配置/停用必须在提交环节就报错，不能「提交成功但没人能审」
            assertFlowReady();
            List<Long> ids = resolveIds(body, "SELECT id FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 "
                    + "AND diff_status = 'REASONED' AND approval_status = '0' ORDER BY id");
            List<Map<String, Object>> targets = new ArrayList<>();
            for (Long id : ids) {
                Map<String, Object> diff = requireDiff(id);
                assertDiffTransition(String.valueOf(diff.get("diffStatus")), "SUBMITTED");
                if (!"0".equals(String.valueOf(diff.get("approvalStatus")))) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "差异行 " + id + " 审批状态不是草稿，不能提交");
                }
                if (!StringUtils.hasText(String.valueOf(diff.get("reasonCode")))
                        || "null".equals(String.valueOf(diff.get("reasonCode")))) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "差异行 " + id + " 未打原因码，不能提交审核");
                }
                targets.add(diff);
            }
            String comment = str(body, "comment");
            for (Map<String, Object> diff : targets) {
                Long id = toLong(diff.get("id"));
                flowClient.call("SUBMIT", FLOW_CODE, id, comment == null ? "提交盘点差异审核" : comment, operator());
                int n = update("UPDATE wms_stocktake_diff SET diff_status = 'SUBMITTED', submit_by = ?, submit_at = NOW(), "
                                + "update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND diff_status = 'REASONED' AND approval_status = '1'",
                        operator(), userId(), id);
                if (n != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "差异行 " + id + " 状态已变化（审批流已受理但本地状态未更新），请刷新后重试");
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("submittedCount", targets.size());
            out.put("diffIds", targets.stream().map(d -> String.valueOf(d.get("id"))).collect(Collectors.toList()));
            out.put("diffStatus", "SUBMITTED");
            out.put("approvalStatus", "1");
            out.put("flowCode", FLOW_CODE);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    // ==================== F-05 审核通过 / 驳回（只改状态，不动数量） ====================

    public Map<String, Object> diffApprove(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_DIFF_APPROVE", () -> {
            List<Long> ids = diffIds(body);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Long id : ids) {
                Map<String, Object> diff = requireDiff(id);
                String diffStatus = String.valueOf(diff.get("diffStatus"));
                String approval = String.valueOf(diff.get("approvalStatus"));
                if (!"1".equals(approval) || !"SUBMITTED".equals(diffStatus)) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "差异行 " + id + " 不在待审核状态（当前 差异状态=" + diffStatus + "，审批状态=" + approval + "）");
                }
                rows.add(diff);
            }
            String comment = str(body, "comment");
            for (Map<String, Object> diff : rows) {
                Long id = toLong(diff.get("id"));
                flowClient.call("APPROVE", FLOW_CODE, id, comment == null ? "盘点差异审核通过" : comment, operator());
                int n = update("UPDATE wms_stocktake_diff SET diff_status = 'APPROVED', approval_status = '2', "
                                + "audit_by = ?, audit_at = NOW(), update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND diff_status = 'SUBMITTED' AND approval_status = '2'",
                        operator(), userId(), id);
                if (n != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "差异行 " + id + " 并发状态已变化，请刷新后重试");
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("approvedCount", rows.size());
            out.put("diffIds", rows.stream().map(d -> String.valueOf(d.get("id"))).collect(Collectors.toList()));
            out.put("diffStatus", "APPROVED");
            out.put("approvalStatus", "2");
            out.put("adjustRequired", true);
            out.put("adjustHint", "审核通过只改状态，不动物流数量；请在「盘点调整」生成调整单后库存才变化");
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    public Map<String, Object> diffReject(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_DIFF_REJECT", () -> {
            String reason = str(body, "rejectReason");
            if (!StringUtils.hasText(reason)) {
                reason = str(body, "comment");
            }
            if (!StringUtils.hasText(reason)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "驳回必须填写原因（rejectReason）");
            }
            List<Long> ids = diffIds(body);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (Long id : ids) {
                Map<String, Object> diff = requireDiff(id);
                String diffStatus = String.valueOf(diff.get("diffStatus"));
                String approval = String.valueOf(diff.get("approvalStatus"));
                if (!"1".equals(approval) || !"SUBMITTED".equals(diffStatus)) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "差异行 " + id + " 不在待审核状态（当前 差异状态=" + diffStatus + "，审批状态=" + approval + "）");
                }
                rows.add(diff);
            }
            for (Map<String, Object> diff : rows) {
                Long id = toLong(diff.get("id"));
                flowClient.call("REJECT", FLOW_CODE, id, reason, operator());
                int n = update("UPDATE wms_stocktake_diff SET diff_status = 'REJECTED', approval_status = '3', "
                                + "reject_reason = ?, audit_by = ?, audit_at = NOW(), update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND diff_status = 'SUBMITTED' AND approval_status = '3'",
                        truncate(reason, 255), operator(), userId(), id);
                if (n != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY, "差异行 " + id + " 并发状态已变化，请刷新后重试");
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("rejectedCount", rows.size());
            out.put("diffIds", rows.stream().map(d -> String.valueOf(d.get("id"))).collect(Collectors.toList()));
            out.put("diffStatus", "REJECTED");
            out.put("approvalStatus", "3");
            out.put("rejectReason", reason);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    public Map<String, Object> diffFlow(Map<String, Object> body) {
        Long diffId = lng(body, "diffId");
        if (diffId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "diffId 必填");
        }
        requireDiff(diffId);
        String user = operator();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("diffId", String.valueOf(diffId));
        out.put("flowCode", FLOW_CODE);
        out.put("flow", flowConfig());
        out.put("state", flowClient.stateOf(FLOW_CODE, diffId, user));
        out.put("records", flowClient.recordsOf(FLOW_CODE, diffId, user));
        return out;
    }

    // ==================== F-06 解冻（存在未审差异必须拒绝） ====================

    public Map<String, Object> unfreeze(Long stocktakeId, Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_STOCKTAKE_UNFREEZE", () -> {
            Map<String, Object> order = invBridge.stocktakeOrder(stocktakeId);
            if (order == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "盘点单不存在：" + stocktakeId);
            }
            Long warehouseId = toLong(order.get("warehouse_id"));
            warehouseScopeGuard.assertWriteWarehouse(warehouseId);
            String stocktakeNo = String.valueOf(order.get("stocktake_no"));

            long pending = pendingDiffCount(stocktakeId);
            if (pending > 0) {
                throw new BusinessException(DIFF_UNREVIEWED,
                        "存在 " + pending + " 条未审核完成的差异（未提交/待审核/已通过未调整），不得解冻盘点单 " + stocktakeNo
                                + "；请先完成差异原因码与审核，或作废无差异行");
            }
            int released = invBridge.releaseStocktakeLocks(stocktakeNo, LOCK_TYPE);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("stocktakeId", String.valueOf(stocktakeId));
            out.put("stocktakeNo", stocktakeNo);
            out.put("releasedCount", released);
            out.put("pendingDiffCount", 0);
            out.put("inventoryWrites", 0);
            return out;
        });
    }

    /** 未审核完成的差异条数（草稿/待审/已通过未调整都算未完成，用于解冻与旧确认守门）。 */
    private long pendingDiffCount(Long stocktakeId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 "
                        + "AND diff_status IN ('NEW', 'REASONED', 'SUBMITTED', 'APPROVED')", Integer.class, stocktakeId);
        return n == null ? 0L : n;
    }

    /** 未审核的差异条数（草稿/待归类/待审；已审核通过的 APPROVED 行正是本次调整对象，不计入）。 */
    private long unreviewedDiffCount(Long stocktakeId) {
        Integer n = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 "
                        + "AND diff_status IN ('NEW', 'REASONED', 'SUBMITTED')", Integer.class, stocktakeId);
        return n == null ? 0L : n;
    }

    // ==================== F-07 生成盘点调整单（唯一动库存的端点） ====================

    public Map<String, Object> diffAdjust(Map<String, Object> body) {
        return idempotent(str(body, "requestId"), "V82_DIFF_ADJUST", () -> {
            Long stocktakeId = lng(body, "stocktakeId");
            if (stocktakeId == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "stocktakeId 必填");
            }
            Map<String, Object> order = invBridge.stocktakeOrder(stocktakeId);
            if (order == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "盘点单不存在：" + stocktakeId);
            }
            Long warehouseId = toLong(order.get("warehouse_id"));
            warehouseScopeGuard.assertWriteWarehouse(warehouseId);
            String stocktakeNo = String.valueOf(order.get("stocktake_no"));

            long pending = unreviewedDiffCount(stocktakeId);
            if (pending > 0) {
                throw new BusinessException(DIFF_UNREVIEWED,
                        "盘点单 " + stocktakeNo + " 还有 " + pending + " 条未审核完成的差异，不得生成调整单（未审不得动库存）");
            }
            List<Map<String, Object>> approved = rows(
                    "SELECT * FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 "
                            + "AND diff_status = 'APPROVED' AND approval_status = '2' ORDER BY id", stocktakeId);
            if (approved.isEmpty()) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "盘点单 " + stocktakeNo + " 没有「已审核通过待调整」的差异行（已调整或全部驳回时不重复生成调整单）");
            }
            BigDecimal rejectedQty = BigDecimal.ZERO;
            for (Map<String, Object> r : rows("SELECT diff_qty FROM wms_stocktake_diff WHERE stocktake_id = ? "
                    + "AND deleted = 0 AND diff_status = 'REJECTED'", stocktakeId)) {
                rejectedQty = rejectedQty.add(numOf(r.get("diffQty")).abs());
            }

            // 解冻必须先于调账：盘亏扣减条件是 qty_on_hand - qty_locked >= qty
            int released = invBridge.releaseStocktakeLocks(stocktakeNo, LOCK_TYPE);

            String adjustNo = QtyUtils.nextNo("STA");
            BigDecimal profit = BigDecimal.ZERO;
            BigDecimal loss = BigDecimal.ZERO;
            int adjusted = 0;
            List<Map<String, Object>> adjustedRows = new ArrayList<>();
            for (Map<String, Object> diff : approved) {
                Long diffId = toLong(diff.get("id"));
                Long inventoryId = toLong(diff.get("inventoryId"));
                BigDecimal diffQty = numOf(diff.get("diffQty"));
                if (diffQty.signum() == 0) {
                    update("UPDATE wms_stocktake_diff SET diff_status = 'ADJUSTED', adjust_no = ?, update_by = ?, "
                            + "update_time = NOW() WHERE id = ? AND diff_status = 'APPROVED' AND approval_status = '2'",
                            adjustNo, userId(), diffId);
                    continue;
                }
                int claim = update("UPDATE wms_stocktake_diff SET diff_status = 'ADJUSTING', adjust_no = ?, "
                                + "update_by = ?, update_time = NOW() "
                                + "WHERE id = ? AND deleted = 0 AND diff_status = 'APPROVED' AND approval_status = '2'",
                        adjustNo, userId(), diffId);
                if (claim != 1) {
                    throw new BusinessException(BizCode.FIELD_READONLY,
                            "差异行 " + diffId + " 状态已变化（可能已被另一请求调整），请刷新后重试");
                }
                try {
                    // 跨库重试幂等：同一调整单号对该库存已写过 ADJUST 流水则不再重复调账
                    Map<String, Object> invRow = invBridge.inventoryRow(inventoryId);
                    if (invRow == null) {
                        throw new BusinessException(BizCode.NOT_FOUND,
                                "库存记录不存在：" + inventoryId + "（盘点单 " + stocktakeNo + "）");
                    }
                    if (!invBridge.adjustTxnExists(adjustNo, invRow)) {
                        applyInventory(diff, adjustNo, stocktakeNo);
                    }
                } catch (RuntimeException e) {
                    // 调账失败回退抢占状态，便于修复后重试（库存未变或已由流水判据保证不重复）
                    update("UPDATE wms_stocktake_diff SET diff_status = 'APPROVED', update_by = ?, update_time = NOW() "
                            + "WHERE id = ? AND diff_status = 'ADJUSTING'", userId(), diffId);
                    throw e;
                }
                if (diffQty.signum() > 0) {
                    profit = profit.add(diffQty);
                } else {
                    loss = loss.add(diffQty.abs());
                }
                adjusted++;
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("diffId", String.valueOf(diffId));
                row.put("inventoryId", String.valueOf(inventoryId));
                row.put("diffQty", plain(diffQty));
                adjustedRows.add(row);
            }

            long adjustId = IdWorker.getId();
            update("INSERT INTO wms_stocktake_adjust (id, adjust_no, stocktake_id, stocktake_no, warehouse_id, "
                            + "diff_count, profit_qty, loss_qty, net_qty, rejected_qty, status, remark, executed_at, "
                            + "request_id, create_by, update_by) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'EXECUTED', ?, NOW(), ?, ?, ?)",
                    adjustId, adjustNo, stocktakeId, stocktakeNo, warehouseId, adjusted, profit, loss,
                    profit.subtract(loss), rejectedQty, "V8.2 盘点差异审核通过后调整", trimToNull(str(body, "requestId")),
                    userId(), userId());
            update("UPDATE wms_stocktake_diff SET diff_status = 'ADJUSTED', adjust_id = ?, update_by = ?, update_time = NOW() "
                    + "WHERE adjust_no = ? AND diff_status = 'ADJUSTING'", adjustId, userId(), adjustNo);

            // 全部差异已审完：盘点单收口 FROZEN→CONFIRMED（不动数量，仅状态）
            int orderClosed = invBridge.markOrderConfirmed(stocktakeId);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("stocktakeId", String.valueOf(stocktakeId));
            out.put("stocktakeNo", stocktakeNo);
            out.put("adjustId", String.valueOf(adjustId));
            out.put("adjustNo", adjustNo);
            out.put("status", "EXECUTED");
            out.put("adjustedCount", adjusted);
            out.put("profitQty", plain(profit));
            out.put("lossQty", plain(loss));
            out.put("netQty", plain(profit.subtract(loss)));
            out.put("rejectedQty", plain(rejectedQty));
            out.put("releasedLockCount", released);
            out.put("orderClosed", orderClosed == 1);
            out.put("rows", adjustedRows);
            out.put("caliber", ADJUST_CALIBER);
            out.put("inventoryWrites", adjusted);
            return out;
        });
    }

    /** 单行调账：盘盈 increaseOnHand / 盘亏 decreaseOnHand，一律带 ADJUST 流水且 ref_no = 调整单号。 */
    private void applyInventory(Map<String, Object> diff, String adjustNo, String stocktakeNo) {
        Long inventoryId = toLong(diff.get("inventoryId"));
        BigDecimal diffQty = numOf(diff.get("diffQty"));
        Map<String, Object> inv = invBridge.inventoryRow(inventoryId);
        if (inv == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "库存记录不存在：" + inventoryId + "（盘点单 " + stocktakeNo + "）");
        }
        String reason = String.valueOf(diff.get("reasonCode"));
        String remark = "V8.2 盘点差异审核通过，原因码 " + reason + "，盘点单 " + stocktakeNo;
        if (diffQty.signum() > 0) {
            InventoryKey key = new InventoryKey(toLong(inv.get("warehouse_id")), toLong(inv.get("owner_id")),
                    toLong(inv.get("sku_id")), toLong(inv.get("location_id")),
                    inv.get("batch_no") == null ? "" : String.valueOf(inv.get("batch_no")),
                    toLocalDate(inv.get("production_date")), toLocalDate(inv.get("expiry_date")),
                    inv.get("owner_type") == null ? "OWNED" : String.valueOf(inv.get("owner_type")));
            inventoryCoreService.increaseOnHand(key, diffQty, TXN_TYPE_ADJUST, adjustNo, remark);
        } else {
            BigDecimal loss = diffQty.negate();
            BigDecimal onHand = numOf(inv.get("qty_on_hand"));
            if (onHand.compareTo(loss) < 0) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "盘亏 " + plain(loss) + " 超过当前在库 " + plain(onHand) + "（盘点期间库存已变动），请重新盘点");
            }
            inventoryCoreService.decreaseOnHand(inventoryId, loss, TXN_TYPE_ADJUST, adjustNo, remark);
        }
    }

    // ==================== F-08 与既有盘点流程的接入点 ====================

    /**
     * 旧「确认调整」端点的守门：只要该盘点单已有 V8.2 差异行，就不允许旧路径解冻 + 直接改库存。
     *
     * <p>为什么必须拦：旧 {@code confirm} 会先解冻再按 snapshot 全量调整，如果 V8.2 已经按审核结果
     * 调过账（或还有未审差异），旧路径再走一次就是重复调账 / 未审动库存。
     * 没有差异行（未启用 V8.2 的盘点单）时本方法直接放行，旧行为完全不变。
     */
    public void assertLegacyConfirmAllowed(Long stocktakeId) {
        if (stocktakeId == null) {
            return;
        }
        Integer total;
        try {
            total = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0", Integer.class,
                    stocktakeId);
        } catch (RuntimeException e) {
            // 迁移未执行（表不存在）时不影响旧流程：V8.2 未启用
            return;
        }
        if (total == null || total == 0) {
            return;
        }
        long pending = pendingDiffCount(stocktakeId);
        if (pending > 0) {
            throw new BusinessException(DIFF_UNREVIEWED,
                    "盘点单存在 " + pending + " 条未审核完成的差异，不得解冻或调整库存；请先在 V8.2 差异审核中完成原因码与审批");
        }
        Integer adjusted = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM wms_stocktake_diff WHERE stocktake_id = ? AND deleted = 0 AND diff_status = 'ADJUSTED'",
                Integer.class, stocktakeId);
        if (adjusted != null && adjusted > 0) {
            throw new BusinessException(DIFF_UNREVIEWED,
                    "该盘点单的差异已由 V8.2 调整单处理 " + adjusted + " 条，禁止再用旧确认端点调账（防重复调整）");
        }
    }

    // ==================== 内部：读取、状态机与守卫 ====================

    private Map<String, Object> requireDiff(Long diffId) {
        Map<String, Object> diff = one("SELECT * FROM wms_stocktake_diff WHERE id = ? AND deleted = 0", diffId);
        if (diff == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "差异行不存在：" + diffId);
        }
        if (diff.get("ownerId") != null) {
            ownerScopeGuard.assertOwnerAllowed(toLong(diff.get("ownerId")));
        }
        return diff;
    }

    /** 差异状态机：只认 {@link #DIFF_TRANSITIONS} 里列出的目标状态，其余一律拒绝并说明原因。 */
    private void assertDiffTransition(String current, String target) {
        if (!StringUtils.hasText(current) || !StringUtils.hasText(target)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "当前状态与目标状态均必填");
        }
        List<String> allowed = DIFF_TRANSITIONS.getOrDefault(current, List.of());
        if (allowed.contains(target)) {
            return;
        }
        String hint = allowed.isEmpty() ? "该状态为终态，不可再跃迁" : "仅允许 " + String.join(" / ", allowed);
        throw new BusinessException(BizCode.FIELD_READONLY,
                "非法状态跃迁：" + current + " → " + target + "（" + hint + "）");
    }

    private List<Long> diffIds(Map<String, Object> body) {
        List<Long> ids = new ArrayList<>();
        Object single = body == null ? null : body.get("diffId");
        if (single != null && StringUtils.hasText(String.valueOf(single))) {
            ids.add(Long.valueOf(String.valueOf(single).trim()));
        }
        Object many = body == null ? null : body.get("diffIds");
        if (many instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && StringUtils.hasText(String.valueOf(o))) {
                    Long v = Long.valueOf(String.valueOf(o).trim());
                    if (!ids.contains(v)) {
                        ids.add(v);
                    }
                }
            }
        }
        if (ids.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "diffId 或 diffIds 必填");
        }
        return ids;
    }

    /** 提交审核支持「按盘点单全量提交」：没给 diffIds 时用 sql 选目标行。 */
    private List<Long> resolveIds(Map<String, Object> body, String sql) {
        if ((body != null && body.get("diffId") != null) || (body != null && body.get("diffIds") instanceof List)) {
            return diffIds(body);
        }
        Long stocktakeId = lng(body, "stocktakeId");
        if (stocktakeId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "stocktakeId 或 diffIds 必填");
        }
        List<Long> ids = jdbcTemplate.queryForList(sql, Long.class, stocktakeId);
        if (ids.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "盘点单 " + stocktakeId + " 没有「已归类待提交」的差异行（请先打原因码）");
        }
        return ids;
    }

    private static void appendText(StringBuilder where, List<Object> args, String col, String v, boolean like) {
        if (!StringUtils.hasText(v)) {
            return;
        }
        where.append(" AND ").append(col);
        if (like) {
            where.append(" LIKE ? ");
            args.add("%" + v.trim() + "%");
        } else {
            where.append(" = ? ");
            args.add(v.trim());
        }
    }

    private void appendOwnerScope(StringBuilder where, String col) {
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
        if (allowed == null) {
            return;
        }
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    private void appendWarehouseScope(StringBuilder where, String col) {
        Set<Long> allowed = warehouseScopeGuard.allowedOrNull();
        if (allowed == null) {
            return;
        }
        if (allowed.isEmpty()) {
            where.append(" AND 1 = 0 ");
            return;
        }
        where.append(" AND ").append(col).append(" IN (")
                .append(allowed.stream().map(String::valueOf).collect(Collectors.joining(","))).append(") ");
    }

    /** 幂等包装：先 beginOrReplay 判回放；失败清占位再抛（与 V7.1 同一写法）。 */
    private Map<String, Object> idempotent(String requestId, String action, Supplier<Map<String, Object>> work) {
        if (!StringUtils.hasText(requestId)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 必填");
        }
        String key = requestId.trim();
        Map<String, Object> replay = idempotentService.beginOrReplay(key, action, "");
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>(replay);
            out.put("replayed", true);
            return out;
        }
        try {
            Map<String, Object> result = work.get();
            result.put("replayed", false);
            idempotentService.finish(key, result);
            return result;
        } catch (RuntimeException e) {
            try {
                jdbcTemplate.update("DELETE FROM wms_request_log WHERE request_id = ?", key);
            } catch (RuntimeException ignored) {
                // 清理失败不掩盖业务异常
            }
            throw e;
        }
    }

    // ==================== 内部：参数与通用工具 ====================

    private static int intParam(Map<String, Object> body, String key, int fallback, int min, int max) {
        Object v = body == null ? null : body.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return fallback;
        }
        return Math.min(max, Math.max(min, intOf(v, fallback)));
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }

    private static LocalDate toLocalDate(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (v instanceof LocalDate d) {
            return d;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : LocalDate.parse(s.substring(0, 10), DATE_FMT);
    }

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    /** 审计 bigint 列（create_by / update_by）必须写用户数字 ID，不能写用户名字符串。 */
    private static Long userId() {
        return UserContext.getUserId();
    }

    private static String str(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static String trimToNull(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }

    private static Long lng(Map<String, Object> b, String key) {
        Object v = b == null ? null : b.get(key);
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return null;
        }
        return Long.valueOf(String.valueOf(v).trim());
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : Long.valueOf(s);
    }

    private static int intOf(Object v, int fallback) {
        if (v == null) {
            return fallback;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static BigDecimal numOf(Object v) {
        if (v == null) {
            return BigDecimal.ZERO;
        }
        if (v instanceof BigDecimal b) {
            return b;
        }
        if (v instanceof Number n) {
            return BigDecimal.valueOf(n.doubleValue());
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? BigDecimal.ZERO : new BigDecimal(s);
    }

    private static String plain(BigDecimal v) {
        if (v == null) {
            return "0";
        }
        return v.setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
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
        return list.isEmpty() ? null : rows(list).get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        return rows(jdbcTemplate.queryForList(sql, args));
    }

    private static List<Map<String, Object>> rows(List<Map<String, Object>> raw) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : raw) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                String key = camel(e.getKey());
                Object val = e.getValue();
                if (val == null) {
                    row.put(key, null);
                    continue;
                }
                if ("id".equals(key) || key.endsWith("Id")) {
                    val = String.valueOf(val);
                } else if (val instanceof BigDecimal bd) {
                    val = plain(bd);
                } else if (val instanceof java.sql.Date d) {
                    val = d.toLocalDate().format(DATE_FMT);
                } else if (val instanceof java.sql.Timestamp ts) {
                    val = ts.toLocalDateTime().withNano(0).toString().replace('T', ' ');
                } else if (val instanceof LocalDate ld) {
                    val = ld.format(DATE_FMT);
                } else if (val instanceof LocalDateTime ldt) {
                    val = ldt.withNano(0).toString().replace('T', ' ');
                }
                row.put(key, val);
            }
            out.add(row);
        }
        return out;
    }

    private static String camel(String s) {
        if (s == null) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') {
                up = true;
            } else if (up) {
                sb.append(Character.toUpperCase(c));
                up = false;
            } else {
                sb.append(Character.toLowerCase(c));
            }
        }
        return sb.toString();
    }

    private static int pageNum(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageNum");
        return v == null || !StringUtils.hasText(String.valueOf(v)) ? 1
                : Math.max(1, Integer.parseInt(String.valueOf(v).trim()));
    }

    private static int pageSize(Map<String, Object> b) {
        Object v = b == null ? null : b.get("pageSize");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return 10;
        }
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
}
