package com.wms_warehouse.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.auth.WarehouseScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.ref.RefNameResolver;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * V8.1 单据级追溯与全链路查询（入库 / 出库对称）。
 *
 * <p><b>口径</b>：链路节点全部由后端只读聚合既有表得到——入库 5 节点
 * （入库单 → 收货记录 → 上架任务 → 库存流水 → 当前库存），出库 6 节点
 * （出库单 → 库存分配 → 拣货任务 → 复核 → 打包 → 发运）。
 * 节点里带 {@code batchNo / snList}，与 V4.0 批次追溯（/v4/trace/forward）与 SN 台账
 * （wms_sn_registry）互通；召回导出直接复用既有 /v4/trace/recall-export，本包不另建导出体系。
 *
 * <p><b>铁律</b>：本版<b>只读</b>——无任何 INSERT/UPDATE/DELETE，不改库存数量、不写流水。
 * 因此本包没有写端点，也不需要 requestId 幂等键。
 *
 * <p><b>性能</b>：单次链路查询强制时间窗（默认 90 天，上限 180 天）+ 节点条数上限
 * （默认 500 行，上限 2000 行），每条流水类 SQL 都带 {@code created_at >= 窗口起点} 与 {@code LIMIT}，
 * 不对流水表做全表扫描；超出上限抛中文业务错误而不是静默截断。
 *
 * <p><b>安全</b>：货主 / 仓库数据权限 fail-closed 收窄进 SQL；越权查询<b>返回空集</b>
 * （HTTP 200 + code 0），不返回 403/500，也不抛异常，避免越权探测。
 * 主库表（单据 / 收货 / 上架 / 拣货 / 复核 / 打包 / 装车）按当前数据源读；
 * 库存域表（流水 / 库存 / 分配）显式限定 {@code wms_inventory.} 库名，与 V4.0/V7.1 同源。
 */
@Service
public class V81TraceService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final ObjectMapper JSON = new ObjectMapper();

    /** 默认查询时间窗（天）。 */
    private static final int DEFAULT_WINDOW_DAYS = 90;
    /** 时间窗硬上限（天），超过直接报错。 */
    private static final int MAX_WINDOW_DAYS = 180;
    /** 默认单次链路节点条数上限。 */
    private static final int DEFAULT_MAX_NODES = 500;
    /** 节点条数硬上限，超过直接报错。 */
    private static final int MAX_NODES_CAP = 2000;
    /** 单个节点挂载的 SN 条数上限（超出只标注 snTotal）。 */
    private static final int SN_PER_NODE = 100;

    /** 链路口径唯一真源（接口 caliber 字段与设计文档同文案）。 */
    private static final String CALIBER = "节点全部由既有表只读聚合："
            + "入库=入库单(wms_inbound_order)→收货记录(wms_receipt_record)→上架任务(wms_putaway_task)"
            + "→库存流水(wms_inventory.wms_inventory_txn)→当前库存(wms_inventory.wms_inventory)；"
            + "出库=出库单(wms_outbound_order)→分配(wms_inventory.wms_allocation)→拣货任务(wms_pick_task)"
            + "→复核(wms_pda_check_record)→打包(wms_package)→发运(wms_load_order/wms_load_order_item/wms_shipment)；"
            + "流水按 ref_order_no 精确匹配且强制时间窗；节点随行带 batchNo，SN 取 wms_sn_registry(同货主+批次)前 "
            + SN_PER_NODE + "条；本版只读，不改任何库存数量";

    private static final List<Map<String, Object>> INBOUND_NODES = List.of(
            nodeDef(1, "INBOUND_ORDER", "入库单", "wms_inbound_order", "order_no 命中入库单，数量=明细 expected_qty 合计"),
            nodeDef(2, "RECEIPT", "收货记录", "wms_receipt_record", "order_id 关联，数量=received_qty"),
            nodeDef(3, "PUTAWAY", "上架任务", "wms_putaway_task", "order_id 关联，数量=done_qty（为 0 时取 task_qty）"),
            nodeDef(4, "TXN", "库存流水", "wms_inventory.wms_inventory_txn", "ref_order_no=单据号 且 created_at≥窗口起点，数量=qty_change"),
            nodeDef(5, "STOCK", "当前库存", "wms_inventory.wms_inventory", "同仓库+同货主+单据 SKU/批次，数量=qty_on_hand"));

    private static final List<Map<String, Object>> OUTBOUND_NODES = List.of(
            nodeDef(1, "OUTBOUND_ORDER", "出库单", "wms_outbound_order", "order_no 命中出库单，数量=明细 order_qty 合计"),
            nodeDef(2, "ALLOCATION", "库存分配", "wms_inventory.wms_allocation", "order_id 关联且 created_at≥窗口起点，数量=allocated_qty"),
            nodeDef(3, "PICK", "拣货任务", "wms_pick_task", "order_id 关联，数量=picked_qty（为 0 时取 task_qty）"),
            nodeDef(4, "CHECK", "复核", "wms_pda_check_record", "order_id 或 order_no 关联，数量=checked_qty"),
            nodeDef(5, "PACKAGE", "打包", "wms_package", "order_id 或 order_no 关联，数量=箱内明细 qty 合计"),
            nodeDef(6, "SHIPMENT", "发运", "wms_load_order/wms_load_order_item/wms_shipment", "装车明细 order_no 或发货单 order_id 关联"));

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OwnerScopeGuard ownerScopeGuard;
    @Autowired
    private WarehouseScopeGuard warehouseScopeGuard;
    @Autowired
    private RefNameResolver refNameResolver;

    // ==================== F-00 元数据与口径 ====================

    public Map<String, Object> meta() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("version", "V8.1");
        out.put("readOnly", true);
        out.put("inventoryWrites", 0);
        out.put("caliber", CALIBER);
        Map<String, Object> defs = new LinkedHashMap<>();
        defs.put("inbound", INBOUND_NODES);
        defs.put("outbound", OUTBOUND_NODES);
        out.put("nodeDefinitions", defs);
        Map<String, Object> limits = new LinkedHashMap<>();
        limits.put("defaultWindowDays", DEFAULT_WINDOW_DAYS);
        limits.put("maxWindowDays", MAX_WINDOW_DAYS);
        limits.put("defaultMaxNodes", DEFAULT_MAX_NODES);
        limits.put("maxNodesCap", MAX_NODES_CAP);
        limits.put("snPerNode", SN_PER_NODE);
        out.put("limits", limits);
        out.put("sourceTables", sourceTables());
        out.put("txnPageFilters", List.of(
                Map.of("field", "refOrderNo", "label", "关联单据号", "mode", "精确匹配，可选入参"),
                Map.of("field", "txnType", "label", "作业类型", "mode", "精确匹配，可选入参")));
        Map<String, Object> perms = new LinkedHashMap<>();
        perms.put("meta", "wms:v8.1:trace");
        perms.put("inbound", "wms:v8.1:inbound");
        perms.put("outbound", "wms:v8.1:outbound");
        out.put("permissions", perms);

        Set<Long> allowedWhs = warehouseScopeGuard.allowedOrNull();
        List<Map<String, Object>> warehouses = rows("SELECT id, warehouse_code, warehouse_name FROM wms_warehouse "
                + "WHERE deleted = 0 ORDER BY id");
        if (allowedWhs != null) {
            warehouses.removeIf(w -> !allowedWhs.contains(toLong(w.get("id"))));
        }
        Set<Long> allowedOwners = ownerScopeGuard.allowedOrNull();
        List<Map<String, Object>> owners = rows("SELECT id, owner_code, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id");
        if (allowedOwners != null) {
            owners.removeIf(o -> !allowedOwners.contains(toLong(o.get("id"))));
        }
        out.put("warehouses", warehouses);
        out.put("owners", owners);
        out.put("warehouseScope", allowedWhs == null ? "ALL" : allowedWhs.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("ownerScope", allowedOwners == null ? "ALL" : allowedOwners.stream().map(String::valueOf).sorted().collect(Collectors.toList()));
        out.put("currentUser", operator());
        out.put("today", today());
        return out;
    }

    // ==================== F-01 入库链路（5 节点） ====================

    public Map<String, Object> inboundTrace(Map<String, Object> body) {
        String orderNo = requireOrderNo(body, "inboundOrderNo", "入库单号");
        int windowDays = windowDays(body);
        int maxNodes = maxNodes(body);
        String windowStart = windowStart(windowDays);

        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND order_no = ? ");
        List<Object> args = new ArrayList<>();
        args.add(orderNo);
        appendScope(where, args, "owner_id", "warehouse_id");
        Long reqOwner = lng(body, "ownerId");
        if (reqOwner != null) {
            where.append(" AND owner_id = ? ");
            args.add(reqOwner);
        }
        Long reqWh = lng(body, "warehouseId");
        if (reqWh != null) {
            where.append(" AND warehouse_id = ? ");
            args.add(reqWh);
        }
        where.append(" LIMIT 1");

        Map<String, Object> doc = one("SELECT id, order_no, order_type, warehouse_id, owner_id, supplier_id, ref_no, "
                + "status, created_at, operator_id FROM wms_inbound_order " + where, args.toArray());
        if (doc == null) {
            return emptyResult("INBOUND", orderNo, windowDays, windowStart, maxNodes,
                    "入库单不存在或无权访问（越权货主/仓库一律返回空集）");
        }

        Long docId = toLong(doc.get("id"));
        Long warehouseId = toLong(doc.get("warehouseId"));
        Long ownerId = toLong(doc.get("ownerId"));
        List<Map<String, Object>> items = rows("SELECT sku_id, batch_no, expected_qty, received_qty, putaway_qty, "
                + "location_id FROM wms_inbound_order_item WHERE deleted = 0 AND order_id = ? ORDER BY line_no, id", docId);
        BigDecimal expectedTotal = BigDecimal.ZERO;
        Set<Long> skuIds = new LinkedHashSet<>();
        Set<String> batchNos = new LinkedHashSet<>();
        for (Map<String, Object> it : items) {
            expectedTotal = expectedTotal.add(num(it.get("expectedQty")));
            Long skuId = toLong(it.get("skuId"));
            if (skuId != null) {
                skuIds.add(skuId);
            }
            String b = str(it.get("batchNo"));
            if (b != null) {
                batchNos.add(b);
            }
        }

        List<Map<String, Object>> nodes = new ArrayList<>();
        SnCache snCache = new SnCache();

        // 节点 1：入库单
        Map<String, Object> n1 = newNode("INBOUND_ORDER", "入库单", doc.get("createdAt"),
                doc.get("operatorId"), expectedTotal, str(doc.get("orderNo")), str(doc.get("status")),
                joinLimited(batchNos, 20), null, null);
        n1.put("detail", detail(
                "orderType", str(doc.get("orderType")),
                "refNo", str(doc.get("refNo")),
                "supplierId", str(doc.get("supplierId")),
                "itemCount", items.size(),
                "expectedQty", plain(expectedTotal)));
        nodes.add(n1);

        // 节点 2：收货记录（逐条）
        for (Map<String, Object> r : rows("SELECT id, sku_id, batch_no, received_qty, location_id, operator_id, received_at "
                + "FROM wms_receipt_record WHERE deleted = 0 AND order_id = ? ORDER BY received_at ASC, id ASC LIMIT ?",
                docId, maxNodes + 1)) {
            Map<String, Object> n = newNode("RECEIPT", "收货记录", r.get("receivedAt"), r.get("operatorId"),
                    num(r.get("receivedQty")), str(doc.get("orderNo")), "已收货", str(r.get("batchNo")),
                    r.get("skuId"), r.get("locationId"));
            n.put("detail", detail("recordId", str(r.get("id"))));
            nodes.add(n);
        }

        // 节点 3：上架任务（逐条）
        for (Map<String, Object> t : rows("SELECT id, task_no, sku_id, from_location, to_location, batch_no, task_qty, done_qty, "
                + "status, assignee_id, created_at, finished_at FROM wms_putaway_task WHERE deleted = 0 AND order_id = ? "
                + "ORDER BY id ASC LIMIT ?", docId, maxNodes + 1)) {
            BigDecimal done = num(t.get("doneQty"));
            BigDecimal qty = done.signum() == 0 ? num(t.get("taskQty")) : done;
            Map<String, Object> n = newNode("PUTAWAY", "上架任务",
                    t.get("finishedAt") == null ? t.get("createdAt") : t.get("finishedAt"),
                    t.get("assigneeId"), qty, str(t.get("taskNo")), str(t.get("status")),
                    str(t.get("batchNo")), t.get("skuId"), t.get("toLocation"));
            n.put("detail", detail("fromLocationId", str(t.get("fromLocation")),
                    "toLocationId", str(t.get("toLocation")),
                    "taskQty", plain(num(t.get("taskQty"))),
                    "doneQty", plain(done),
                    "createdAt", fmt(t.get("createdAt"))));
            nodes.add(n);
        }

        // 节点 4：库存流水（单据号 + 时间窗 + 条数上限）
        for (Map<String, Object> x : rows("SELECT txn_no, txn_type, sku_id, location_id, batch_no, qty_change, qty_after, "
                + "operator_id, remark, created_at FROM wms_inventory.wms_inventory_txn WHERE deleted = 0 "
                + "AND ref_order_no = ? AND created_at >= ? ORDER BY created_at ASC, id ASC LIMIT ?",
                orderNo, windowStart, maxNodes + 1)) {
            Map<String, Object> n = newNode("TXN", "库存流水", x.get("createdAt"), x.get("operatorId"),
                    num(x.get("qtyChange")), str(x.get("txnNo")), str(x.get("txnType")),
                    str(x.get("batchNo")), x.get("skuId"), x.get("locationId"));
            n.put("detail", detail("txnType", str(x.get("txnType")),
                    "qtyAfter", plain(num(x.get("qtyAfter"))),
                    "remark", str(x.get("remark"))));
            nodes.add(n);
        }

        // 节点 5：当前库存（快照节点，同仓库 + 同货主 + 单据 SKU/批次）
        StringBuilder stockWhere = new StringBuilder(" WHERE deleted = 0 AND warehouse_id = ? AND owner_id = ? ");
        List<Object> stockArgs = new ArrayList<>();
        stockArgs.add(warehouseId);
        stockArgs.add(ownerId);
        if (!skuIds.isEmpty()) {
            stockWhere.append(" AND sku_id IN (").append(placeholders(skuIds.size())).append(") ");
            stockArgs.addAll(skuIds);
        }
        if (!batchNos.isEmpty()) {
            stockWhere.append(" AND batch_no IN (").append(placeholders(batchNos.size())).append(") ");
            stockArgs.addAll(batchNos);
        }
        stockWhere.append(" ORDER BY qty_on_hand DESC, id ASC LIMIT ?");
        stockArgs.add(maxNodes + 1);
        for (Map<String, Object> s : rows("SELECT id, sku_id, location_id, batch_no, qty_on_hand, qty_allocated, qty_locked, "
                + "update_time FROM wms_inventory.wms_inventory " + stockWhere, stockArgs.toArray())) {
            Map<String, Object> n = newNode("STOCK", "当前库存", s.get("updateTime"), null,
                    num(s.get("qtyOnHand")), str(doc.get("orderNo")), "当前库存",
                    str(s.get("batchNo")), s.get("skuId"), s.get("locationId"));
            n.put("detail", detail("inventoryId", str(s.get("id")),
                    "allocatedQty", plain(num(s.get("qtyAllocated"))),
                    "lockedQty", plain(num(s.get("qtyLocked")))));
            nodes.add(n);
        }

        Map<String, Object> head = new LinkedHashMap<>();
        head.put("orderType", "INBOUND");
        head.put("orderNo", orderNo);
        head.put("orderStatus", str(doc.get("status")));
        head.put("orderTypeCode", str(doc.get("orderType")));
        head.put("warehouseId", str(warehouseId));
        head.put("ownerId", str(ownerId));
        head.put("supplierId", str(doc.get("supplierId")));
        head.put("refNo", str(doc.get("refNo")));
        head.put("orderCreatedAt", fmt(doc.get("createdAt")));
        head.put("expectedQty", plain(expectedTotal));
        return finish(head, nodes, snCache, ownerId, batchNos, windowDays, windowStart, maxNodes);
    }

    // ==================== F-02 出库链路（6 节点） ====================

    public Map<String, Object> outboundTrace(Map<String, Object> body) {
        String orderNo = requireOrderNo(body, "outboundOrderNo", "出库单号");
        int windowDays = windowDays(body);
        int maxNodes = maxNodes(body);
        String windowStart = windowStart(windowDays);

        StringBuilder where = new StringBuilder(" WHERE deleted = 0 AND order_no = ? ");
        List<Object> args = new ArrayList<>();
        args.add(orderNo);
        appendScope(where, args, "owner_id", "warehouse_id");
        Long reqOwner = lng(body, "ownerId");
        if (reqOwner != null) {
            where.append(" AND owner_id = ? ");
            args.add(reqOwner);
        }
        Long reqWh = lng(body, "warehouseId");
        if (reqWh != null) {
            where.append(" AND warehouse_id = ? ");
            args.add(reqWh);
        }
        where.append(" LIMIT 1");

        Map<String, Object> doc = one("SELECT id, order_no, order_type, warehouse_id, owner_id, customer_id, ref_no, status, "
                + "priority, carrier, tracking_no, created_at, updated_at, create_by FROM wms_outbound_order "
                + where, args.toArray());
        if (doc == null) {
            return emptyResult("OUTBOUND", orderNo, windowDays, windowStart, maxNodes,
                    "出库单不存在或无权访问（越权货主/仓库一律返回空集）");
        }

        Long docId = toLong(doc.get("id"));
        List<Map<String, Object>> items = rows("SELECT sku_id, batch_no, order_qty, allocated_qty, picked_qty, shipped_qty "
                + "FROM wms_outbound_order_item WHERE deleted = 0 AND order_id = ? ORDER BY line_no, id", docId);
        BigDecimal orderTotal = BigDecimal.ZERO;
        Set<String> batchNos = new LinkedHashSet<>();
        for (Map<String, Object> it : items) {
            orderTotal = orderTotal.add(num(it.get("orderQty")));
            String b = str(it.get("batchNo"));
            if (b != null) {
                batchNos.add(b);
            }
        }

        List<Map<String, Object>> nodes = new ArrayList<>();
        SnCache snCache = new SnCache();

        // 节点 1：出库单
        Map<String, Object> n1 = newNode("OUTBOUND_ORDER", "出库单", doc.get("createdAt"),
                doc.get("createBy"), orderTotal, str(doc.get("orderNo")), str(doc.get("status")),
                joinLimited(batchNos, 20), null, null);
        n1.put("detail", detail("orderTypeCode", str(doc.get("orderType")),
                "refNo", str(doc.get("refNo")),
                "customerId", str(doc.get("customerId")),
                "priority", str(doc.get("priority")),
                "carrier", str(doc.get("carrier")),
                "trackingNo", str(doc.get("trackingNo")),
                "itemCount", items.size(),
                "orderQty", plain(orderTotal)));
        nodes.add(n1);

        // 节点 2：库存分配
        for (Map<String, Object> a : rows("SELECT id, sku_id, location_id, batch_no, allocated_qty, status, created_at "
                + "FROM wms_inventory.wms_allocation WHERE deleted = 0 AND order_id = ? AND created_at >= ? "
                + "ORDER BY created_at ASC, id ASC LIMIT ?", docId, windowStart, maxNodes + 1)) {
            Map<String, Object> n = newNode("ALLOCATION", "库存分配", a.get("createdAt"), null,
                    num(a.get("allocatedQty")), str(doc.get("orderNo")),
                    "1".equals(String.valueOf(a.get("status"))) ? "有效" : "已释放",
                    str(a.get("batchNo")), a.get("skuId"), a.get("locationId"));
            n.put("detail", detail("allocationId", str(a.get("id")), "status", str(a.get("status"))));
            nodes.add(n);
        }

        // 节点 3：拣货任务
        for (Map<String, Object> p : rows("SELECT task_no, sku_id, location_id, batch_no, task_qty, picked_qty, wave_no, status, "
                + "assignee_id, created_at, finished_at FROM wms_pick_task WHERE deleted = 0 AND order_id = ? "
                + "ORDER BY id ASC LIMIT ?", docId, maxNodes + 1)) {
            BigDecimal picked = num(p.get("pickedQty"));
            BigDecimal qty = picked.signum() == 0 ? num(p.get("taskQty")) : picked;
            Map<String, Object> n = newNode("PICK", "拣货任务",
                    p.get("finishedAt") == null ? p.get("createdAt") : p.get("finishedAt"),
                    p.get("assigneeId"), qty, str(p.get("taskNo")), str(p.get("status")),
                    str(p.get("batchNo")), p.get("skuId"), p.get("locationId"));
            n.put("detail", detail("waveNo", str(p.get("waveNo")),
                    "taskQty", plain(num(p.get("taskQty"))),
                    "pickedQty", plain(picked),
                    "createdAt", fmt(p.get("createdAt"))));
            nodes.add(n);
        }

        // 节点 4：复核
        for (Map<String, Object> c : rows("SELECT check_no, checker, checked_qty, status, checked_at, detail_json "
                + "FROM wms_pda_check_record WHERE deleted = 0 AND (order_id = ? OR order_no = ?) "
                + "ORDER BY checked_at ASC, id ASC LIMIT ?", docId, orderNo, maxNodes + 1)) {
            Map<String, Object> n = newNode("CHECK", "复核", c.get("checkedAt"), null, num(c.get("checkedQty")),
                    str(c.get("checkNo")), str(c.get("status")), null, null, null);
            n.put("operatorName", str(c.get("checker")));
            n.put("detail", detail("checker", str(c.get("checker")), "detailJson", str(c.get("detailJson"))));
            nodes.add(n);
        }

        // 节点 5：打包（数量=箱内明细 qty 合计；item_json 解析失败只回显原文）
        for (Map<String, Object> k : rows("SELECT package_no, item_json, theory_weight, actual_weight, status, `operator`, "
                + "create_time FROM wms_package WHERE deleted = 0 AND (order_id = ? OR order_no = ?) "
                + "ORDER BY id ASC LIMIT ?", docId, orderNo, maxNodes + 1)) {
            Map<String, Object> n = newNode("PACKAGE", "打包", k.get("createTime"), null,
                    packageQty(str(k.get("itemJson"))), str(k.get("packageNo")), str(k.get("status")),
                    null, null, null);
            n.put("operatorName", str(k.get("operator")));
            n.put("detail", detail("operator", str(k.get("operator")),
                    "theoryWeight", plain(num(k.get("theoryWeight"))),
                    "actualWeight", plain(num(k.get("actualWeight"))),
                    "itemJson", str(k.get("itemJson"))));
            nodes.add(n);
        }

        // 节点 6：发运（装车单优先，其次发货单，最后退化为出库单自身的承运信息）
        List<Map<String, Object>> loads = rows("SELECT i.staging_location, i.loaded_at, l.load_no, l.carrier, l.vehicle_no, "
                + "l.seal_no, l.status, l.shipped_at, l.create_time, l.create_by FROM wms_load_order_item i "
                + "JOIN wms_load_order l ON l.id = i.load_id AND l.deleted = 0 "
                + "WHERE i.deleted = 0 AND i.order_no = ? ORDER BY i.id ASC LIMIT ?", orderNo, maxNodes + 1);
        for (Map<String, Object> l : loads) {
            Object occurredAt = l.get("shippedAt") != null ? l.get("shippedAt")
                    : (l.get("loadedAt") != null ? l.get("loadedAt") : l.get("createTime"));
            Map<String, Object> n = newNode("SHIPMENT", "发运", occurredAt, null, null,
                    str(l.get("loadNo")), str(l.get("status")), null, null, null);
            n.put("operatorName", str(l.get("createBy")));
            n.put("detail", detail("carrier", str(l.get("carrier")),
                    "vehicleNo", str(l.get("vehicleNo")),
                    "sealNo", str(l.get("sealNo")),
                    "stagingLocation", str(l.get("stagingLocation")),
                    "source", "wms_load_order"));
            nodes.add(n);
        }
        List<Map<String, Object>> shipments = rows("SELECT shipment_no, carrier, tracking_no, package_count, total_weight, "
                + "status, shipped_at FROM wms_shipment WHERE deleted = 0 AND order_id = ? ORDER BY id ASC LIMIT ?",
                docId, maxNodes + 1);
        for (Map<String, Object> s : shipments) {
            Map<String, Object> n = newNode("SHIPMENT", "发运", s.get("shippedAt"), null, null,
                    str(s.get("shipmentNo")), str(s.get("status")), null, null, null);
            n.put("detail", detail("carrier", str(s.get("carrier")),
                    "trackingNo", str(s.get("trackingNo")),
                    "packageCount", str(s.get("packageCount")),
                    "totalWeight", plain(num(s.get("totalWeight"))),
                    "source", "wms_shipment"));
            nodes.add(n);
        }
        if (loads.isEmpty() && shipments.isEmpty() && "SHIPPED".equalsIgnoreCase(str(doc.get("status")))) {
            Map<String, Object> n = newNode("SHIPMENT", "发运", doc.get("updatedAt"), doc.get("createBy"), null,
                    str(doc.get("orderNo")), str(doc.get("status")), null, null, null);
            n.put("detail", detail("carrier", str(doc.get("carrier")),
                    "trackingNo", str(doc.get("trackingNo")),
                    "source", "wms_outbound_order（无装车单/发货单，退化为单据自身承运信息）"));
            nodes.add(n);
        }

        Map<String, Object> head = new LinkedHashMap<>();
        head.put("orderType", "OUTBOUND");
        head.put("orderNo", orderNo);
        head.put("orderStatus", str(doc.get("status")));
        head.put("orderTypeCode", str(doc.get("orderType")));
        head.put("warehouseId", str(doc.get("warehouseId")));
        head.put("ownerId", str(doc.get("ownerId")));
        head.put("customerId", str(doc.get("customerId")));
        head.put("refNo", str(doc.get("refNo")));
        head.put("carrier", str(doc.get("carrier")));
        head.put("trackingNo", str(doc.get("trackingNo")));
        head.put("orderCreatedAt", fmt(doc.get("createdAt")));
        head.put("orderQty", plain(orderTotal));
        return finish(head, nodes, snCache, toLong(doc.get("ownerId")), batchNos, windowDays, windowStart, maxNodes);
    }

    // ==================== 内部：组装与校验 ====================

    /** 排序 → 序号 → SN 挂载 → 名称回填 → 条数上限校验。 */
    private Map<String, Object> finish(Map<String, Object> head, List<Map<String, Object>> nodes, SnCache snCache,
                                       Long ownerId, Set<String> docBatches, int windowDays, String windowStart, int maxNodes) {
        if (nodes.size() > maxNodes) {
            throw new BusinessException(BizCode.BIZ_FAIL, "链路节点数超过单次上限 " + maxNodes + " 行（实际≥"
                    + nodes.size() + " 行），请缩小时间窗（当前 " + windowDays + " 天）后重试");
        }
        nodes.sort(Comparator.comparing((Map<String, Object> n) ->
                str(n.get("occurredAt")) == null ? "\uffff" : str(n.get("occurredAt"))));
        int seq = 1;
        for (Map<String, Object> n : nodes) {
            n.put("seq", seq++);
            String batchNo = str(n.get("batchNo"));
            if (batchNo != null) {
                n.put("snList", snCache.snsOf(ownerId, batchNo));
                n.put("snTotal", snCache.total(ownerId, batchNo));
            }
        }
        refNameResolver.fillUsers(nodes, n -> asLong(n.get("operatorId")), (n, name) -> n.put("operatorName", name));
        refNameResolver.fillLocations(nodes, n -> asLong(n.get("locationId")), (n, name) -> n.put("locationCode", name));
        refNameResolver.fillSkus(nodes, n -> asLong(n.get("skuId")), (n, name) -> n.put("skuName", name));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", CALIBER);
        out.put("readOnly", true);
        out.put("inventoryWrites", 0);
        out.putAll(head);
        out.put("windowDays", windowDays);
        out.put("windowStart", windowStart);
        out.put("maxNodes", maxNodes);
        out.put("nodeCount", nodes.size());
        out.put("nodeTypes", new ArrayList<>(nodes.stream().map(n -> String.valueOf(n.get("nodeType")))
                .collect(Collectors.toCollection(LinkedHashSet::new))));
        out.put("batchNos", new ArrayList<>(docBatches));
        out.put("nodes", nodes);
        out.put("sourceTables", sourceTables());
        out.put("emptyReason", null);
        return out;
    }

    /** 越权 / 单据不存在：返回空集（HTTP 200 + code 0），不抛 403/500。 */
    private Map<String, Object> emptyResult(String orderType, String orderNo, int windowDays, String windowStart,
                                            int maxNodes, String emptyReason) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("caliber", CALIBER);
        out.put("readOnly", true);
        out.put("inventoryWrites", 0);
        out.put("orderType", orderType);
        out.put("orderNo", orderNo);
        out.put("windowDays", windowDays);
        out.put("windowStart", windowStart);
        out.put("maxNodes", maxNodes);
        out.put("nodeCount", 0);
        out.put("nodeTypes", List.of());
        out.put("batchNos", List.of());
        out.put("nodes", List.of());
        out.put("sourceTables", sourceTables());
        out.put("emptyReason", emptyReason);
        return out;
    }

    private static List<String> sourceTables() {
        return List.of("wms_inbound_order", "wms_inbound_order_item", "wms_receipt_record", "wms_putaway_task",
                "wms_inventory.wms_inventory_txn", "wms_inventory.wms_inventory",
                "wms_outbound_order", "wms_outbound_order_item", "wms_inventory.wms_allocation",
                "wms_pick_task", "wms_pda_check_record", "wms_package", "wms_load_order", "wms_load_order_item",
                "wms_shipment", "wms_sn_registry");
    }

    private static Map<String, Object> nodeDef(int seq, String type, String label, String table, String rule) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("seq", seq);
        m.put("nodeType", type);
        m.put("nodeLabel", label);
        m.put("sourceTable", table);
        m.put("rule", rule);
        return m;
    }

    private static Map<String, Object> newNode(String type, String label, Object occurredAt, Object operatorId,
                                               BigDecimal qty, String docNo, String status, String batchNo,
                                               Object skuId, Object locationId) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("nodeType", type);
        n.put("nodeLabel", label);
        n.put("occurredAt", fmt(occurredAt));
        n.put("operatorId", operatorId == null ? null : String.valueOf(operatorId));
        n.put("operatorName", null);
        n.put("qty", qty == null ? null : plain(qty));
        n.put("docNo", docNo);
        n.put("status", status);
        n.put("batchNo", batchNo);
        n.put("skuId", skuId == null ? null : String.valueOf(skuId));
        n.put("skuName", null);
        n.put("locationId", locationId == null ? null : String.valueOf(locationId));
        n.put("locationCode", null);
        n.put("snList", List.of());
        n.put("snTotal", 0);
        n.put("detail", new LinkedHashMap<String, Object>());
        return n;
    }

    private static Map<String, Object> detail(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    /** SN 逐批次查询缓存：一个批次只查一次，避免 N+1。 */
    private final class SnCache {
        private final Map<String, List<String>> cache = new LinkedHashMap<>();
        private final Map<String, Integer> totals = new LinkedHashMap<>();

        List<String> snsOf(Long ownerId, String batchNo) {
            if (ownerId == null || batchNo == null) {
                return List.of();
            }
            String key = ownerId + "#" + batchNo;
            return cache.computeIfAbsent(key, k -> rows(
                    "SELECT sn_code FROM wms_sn_registry WHERE deleted = 0 AND owner_id = ? AND batch_no = ? "
                            + "ORDER BY id ASC LIMIT ?", ownerId, batchNo, SN_PER_NODE)
                    .stream().map(r -> str(r.get("snCode"))).filter(Objects::nonNull).collect(Collectors.toList()));
        }

        int total(Long ownerId, String batchNo) {
            if (ownerId == null || batchNo == null) {
                return 0;
            }
            String key = ownerId + "#" + batchNo;
            Integer t = totals.get(key);
            if (t == null) {
                t = count("SELECT COUNT(*) FROM wms_sn_registry WHERE deleted = 0 AND owner_id = ? AND batch_no = ?",
                        ownerId, batchNo);
                totals.put(key, t);
            }
            return t;
        }
    }

    /** 打包节点数量：item_json 为自由文本，解析失败返回 null（不阻断链路）。 */
    private static BigDecimal packageQty(String itemJson) {
        if (!StringUtils.hasText(itemJson)) {
            return null;
        }
        try {
            JsonNode root = JSON.readTree(itemJson);
            if (root == null || !root.isArray()) {
                return null;
            }
            BigDecimal sum = BigDecimal.ZERO;
            boolean any = false;
            for (JsonNode item : root) {
                JsonNode qty = item.get("qty");
                if (qty != null && qty.isNumber()) {
                    sum = sum.add(qty.decimalValue());
                    any = true;
                }
            }
            return any ? sum : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 内部：参数、窗口与数据权限 ====================

    private static String requireOrderNo(Map<String, Object> body, String key, String label) {
        String v = str(body == null ? null : body.get(key));
        if (v == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, label + "不能为空（" + key + "）");
        }
        return v;
    }

    /** 时间窗：默认 90 天，允许 1~180 天，超出上限给明确中文错误。 */
    private int windowDays(Map<String, Object> body) {
        Object v = body == null ? null : body.get("windowDays");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return DEFAULT_WINDOW_DAYS;
        }
        int n = intOf(v, DEFAULT_WINDOW_DAYS);
        if (n < 1 || n > MAX_WINDOW_DAYS) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "查询时间窗必须为 1~" + MAX_WINDOW_DAYS + " 天（本次传入 " + n + " 天）");
        }
        return n;
    }

    /** 节点条数上限：默认 500，允许 1~2000，超出上限给明确中文错误。 */
    private int maxNodes(Map<String, Object> body) {
        Object v = body == null ? null : body.get("maxNodes");
        if (v == null || !StringUtils.hasText(String.valueOf(v))) {
            return DEFAULT_MAX_NODES;
        }
        int n = intOf(v, DEFAULT_MAX_NODES);
        if (n < 1 || n > MAX_NODES_CAP) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "单次链路节点条数上限必须为 1~" + MAX_NODES_CAP + " 行（本次传入 " + n + " 行）");
        }
        return n;
    }

    private static String windowStart(int windowDays) {
        return LocalDateTime.now().minusDays(windowDays).format(TS);
    }

    /** 货主/仓库数据权限 fail-closed 收窄；空集直接 1=0，让查询返回空集而不是越权数据。 */
    private void appendScope(StringBuilder where, List<Object> args, String ownerCol, String whCol) {
        Set<Long> owners = ownerScopeGuard.allowedOrNull();
        if (owners != null) {
            if (owners.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND ").append(ownerCol).append(" IN (").append(placeholders(owners.size())).append(") ");
                args.addAll(owners);
            }
        }
        Set<Long> whs = warehouseScopeGuard.allowedOrNull();
        if (whs != null) {
            if (whs.isEmpty()) {
                where.append(" AND 1 = 0 ");
            } else {
                where.append(" AND ").append(whCol).append(" IN (").append(placeholders(whs.size())).append(") ");
                args.addAll(whs);
            }
        }
    }

    // ==================== 内部：通用工具 ====================

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> list = rows(sql, args);
        return list.isEmpty() ? null : list.get(0);
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : jdbcTemplate.queryForList(sql, args)) {
            Map<String, Object> row = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : r.entrySet()) {
                row.put(camel(e.getKey()), e.getValue());
            }
            out.add(row);
        }
        return out;
    }

    private int count(String sql, Object... args) {
        Integer c = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return c == null ? 0 : c;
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

    private static String placeholders(int size) {
        return String.join(",", Collections.nCopies(size, "?"));
    }

    private static String joinLimited(Set<String> values, int max) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        List<String> list = new ArrayList<>(values);
        String joined = String.join(",", list.subList(0, Math.min(max, list.size())));
        return list.size() > max ? joined + " 等 " + list.size() + " 个批次" : joined;
    }

    private static String fmt(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().withNano(0).format(TS);
        }
        if (v instanceof LocalDateTime ldt) {
            return ldt.withNano(0).format(TS);
        }
        if (v instanceof java.sql.Date d) {
            return d.toLocalDate().atStartOfDay().format(TS);
        }
        if (v instanceof LocalDate ld) {
            return ld.atStartOfDay().format(TS);
        }
        if (v instanceof java.util.Date d) {
            return new java.sql.Timestamp(d.getTime()).toLocalDateTime().withNano(0).format(TS);
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s.replace('T', ' ');
    }

    private static String plain(BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static String str(Object v) {
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v).trim();
        return s.isEmpty() ? null : s;
    }

    private static Long lng(Map<String, Object> body, String key) {
        Object v = body == null ? null : body.get(key);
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

    private static Long asLong(Object v) {
        try {
            return toLong(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static int intOf(Object v, int fallback) {
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static BigDecimal num(Object v) {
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

    private static String operator() {
        String u = UserContext.getUsername();
        return u == null ? "system" : u;
    }

    private static String today() {
        return LocalDate.now().format(DATE_FMT);
    }
}
