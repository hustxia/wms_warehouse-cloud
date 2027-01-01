package com.wms_warehouse.service;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.wms_warehouse.common.auth.OwnerScopeGuard;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.ref.RefNameResolver;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.util.CsvExport;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V4.0 F-05：多货主计费与账单。
 *
 * <p>计费基数严格取自流水与在库快照（与对账同源），不从单据表另拼口径；
 * 按「货主 × 账期」+ requestId 幂等出账，支持确认、冲红与冲红后重出。
 */
@DS("master")
@Service
public class V40BillingService {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OwnerScopeGuard ownerScopeGuard;

    @Autowired
    private RefNameResolver refNameResolver;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> generate(Map<String, Object> body) {
        Long ownerId = body.get("ownerId") == null ? null : Long.valueOf(String.valueOf(body.get("ownerId")));
        if (ownerId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "ownerId 不能为空");
        }
        ownerScopeGuard.assertOwnerAllowed(ownerId);
        LocalDate start = date(body.get("periodStart"));
        LocalDate end = date(body.get("periodEnd"));
        if (start == null || end == null || end.isBefore(start)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "账期不合法：periodStart/periodEnd 需为 yyyy-MM-dd 且起<=止");
        }
        String requestId = str(body.get("requestId"));
        if (requestId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 不能为空");
        }
        List<Map<String, Object>> byRequest = jdbcTemplate.queryForList(
                "SELECT * FROM wms_bill WHERE request_id=? AND deleted=0", requestId);
        if (!byRequest.isEmpty()) {
            Map<String, Object> r = byRequest.get(0);
            return reply(r, true);
        }
        List<Map<String, Object>> byPeriod = jdbcTemplate.queryForList("""
                SELECT * FROM wms_bill WHERE owner_id=? AND period_start=? AND period_end=?
                  AND status='DRAFT' AND deleted=0 LIMIT 1
                """, ownerId, java.sql.Date.valueOf(start), java.sql.Date.valueOf(end));
        if (!byPeriod.isEmpty()) {
            return reply(byPeriod.get(0), true);
        }

        long days = java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1;
        // 1. 期末在库快照（口径同源：库存域快照）
        BigDecimal onHand = nz(jdbcTemplate.queryForObject("""
                SELECT SUM(qty_on_hand) FROM wms_inventory.wms_inventory
                WHERE deleted=0 AND owner_id=? AND create_time <= ?
                """, BigDecimal.class, ownerId, java.sql.Timestamp.valueOf(end.atTime(23, 59, 59))));
        // 2. 账期内流水绝对量（已完成动作，未完结单据不计入）
        BigDecimal txnQty = nz(jdbcTemplate.queryForObject("""
                SELECT SUM(ABS(qty_change)) FROM wms_inventory.wms_inventory_txn
                WHERE deleted=0 AND owner_id=? AND created_at >= ? AND created_at <= ?
                  AND txn_type IN ('RECEIPT','PUTAWAY','PICK','SHIP','INBOUND_INCREASE','OUTBOUND_PICK')
                """, BigDecimal.class, ownerId, java.sql.Timestamp.valueOf(start.atStartOfDay()),
                java.sql.Timestamp.valueOf(end.atTime(23, 59, 59))));

        List<Map<String, Object>> rules = jdbcTemplate.queryForList("""
                SELECT * FROM wms_billing_rule WHERE deleted=0 AND status=1
                  AND owner_id IN (0, ?) ORDER BY owner_id DESC, id ASC
                """, ownerId);
        Map<String, Map<String, Object>> best = new LinkedHashMap<>();
        for (Map<String, Object> rule : rules) {
            best.putIfAbsent(String.valueOf(rule.get("fee_type")), rule);
        }
        BigDecimal total = BigDecimal.ZERO;
        List<Object[]> items = new ArrayList<>();
        for (Map<String, Object> rule : best.values()) {
            String mode = String.valueOf(rule.get("calc_mode"));
            BigDecimal base, qtyDays;
            String source;
            switch (mode) {
                case "QTY_DAY" -> {
                    base = onHand;
                    qtyDays = onHand.multiply(BigDecimal.valueOf(days));
                    source = "期末在库快照 × 账期天数(" + days + ")";
                }
                case "POOL_DAY" -> {
                    base = onHand;
                    qtyDays = BigDecimal.valueOf(days);
                    source = "账期天数(" + days + ") × 在库池";
                }
                case "FIXED" -> {
                    base = BigDecimal.ONE;
                    qtyDays = BigDecimal.ONE;
                    source = "固定计费项";
                }
                default -> {
                    base = txnQty;
                    qtyDays = txnQty;
                    source = "账期内 wms_inventory_txn 流水绝对量之和";
                }
            }
            BigDecimal price = nz((BigDecimal) rule.get("unit_price"));
            BigDecimal amount = qtyDays.multiply(price).setScale(2, RoundingMode.HALF_UP);
            total = total.add(amount);
            items.add(new Object[]{rule.get("fee_type"), rule.get("fee_name"), base, qtyDays,
                    price, amount, source});
        }
        String billNo = "BILL-" + ownerId + "-" + start.toString().replace("-", "") + "-" + end.toString().replace("-", "")
                + "-" + System.nanoTime() % 100000;
        jdbcTemplate.update("""
                INSERT INTO wms_bill
                    (bill_no, owner_id, period_start, period_end, status, total_amount, request_id, remark, create_by)
                VALUES (?, ?, ?, ?, 'DRAFT', ?, ?, ?, ?)
                """, billNo, ownerId, java.sql.Date.valueOf(start), java.sql.Date.valueOf(end),
                total, requestId, str(body.get("remark")),
                UserContext.getUsername() == null ? "system" : UserContext.getUsername());
        Long billId = jdbcTemplate.queryForObject("SELECT id FROM wms_bill WHERE bill_no=?", Long.class, billNo);
        for (Object[] it : items) {
            jdbcTemplate.update("""
                    INSERT INTO wms_bill_item
                        (bill_id, owner_id, fee_type, fee_name, calc_base, qty_days, unit_price, amount, source_ref, create_by)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """, billId, ownerId, it[0], it[1], it[2], it[3], it[4], it[5], it[6],
                    UserContext.getUsername() == null ? "system" : UserContext.getUsername());
        }
        return reply(jdbcTemplate.queryForMap("SELECT * FROM wms_bill WHERE id=?", billId), false);
    }

    public Map<String, Object> page(Map<String, Object> body) {
        int pageNum = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int pageSize = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        StringBuilder where = new StringBuilder(" WHERE deleted = 0 ");
        List<Object> args = new ArrayList<>();
        Set<Long> allowed = ownerScopeGuard.allowedOrNull();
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
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM wms_bill " + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add((pageNum - 1) * pageSize);
        pageArgs.add(pageSize);
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT id, bill_no, owner_id, period_start, period_end, status, total_amount,
                       request_id, confirmed_at, voided_at, create_time
                FROM wms_bill """ + where + " ORDER BY id DESC LIMIT ?, ?", pageArgs.toArray());
        for (Map<String, Object> r : rows) {
            r.put("id", String.valueOf(r.get("id")));
            r.put("ownerId", String.valueOf(r.get("owner_id")));
            r.put("billNo", r.get("bill_no"));
            r.put("periodStart", day(r.get("period_start")));
            r.put("periodEnd", day(r.get("period_end")));
            r.put("totalAmount", r.get("total_amount"));
            r.put("statusLabel", labelBillStatus(r.get("status")));
        }
        refNameResolver.fillOwners(rows, r -> asLong(r.get("ownerId")), (r, n) -> r.put("ownerName", n));
        return Map.of("total", total == null ? 0 : total, "pageNum", pageNum, "pageSize", pageSize, "records", rows);
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> confirm(Long id) {
        return changeStatus(id, "DRAFT", "CONFIRMED", "confirmed_at");
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> voidBill(Long id) {
        // 冲红允许对 DRAFT 与 CONFIRMED 账单执行，冲红后账期可重出
        Map<String, Object> r = changeStatuses(id, Set.of("DRAFT", "CONFIRMED"), "VOID", "voided_at");
        jdbcTemplate.update("UPDATE wms_bill_item SET deleted=1, update_time=NOW() WHERE bill_id=? AND deleted=0", id);
        return r;
    }

    public ResponseEntity<byte[]> export(Long id) {
        List<Map<String, Object>> b = jdbcTemplate.queryForList(
                "SELECT * FROM wms_bill WHERE id=? AND deleted=0", id);
        if (b.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "账单不存在：" + id);
        }
        ownerScopeGuard.assertQueryAllowed(Long.valueOf(String.valueOf(b.get(0).get("owner_id"))));
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
                SELECT fee_type, fee_name, calc_base, qty_days, unit_price, amount, source_ref
                FROM wms_bill_item WHERE bill_id=? AND deleted=0 ORDER BY id
                """, id);
        return CsvExport.response("wms-v4-bill-" + b.get(0).get("bill_no") + ".csv",
                List.of("计费项", "名称", "计费基数", "计费量/量×天", "单价", "金额", "口径来源"),
                List.of("fee_type", "fee_name", "calc_base", "qty_days", "unit_price", "amount", "source_ref"),
                rows);
    }

    private Map<String, Object> changeStatus(Long id, String from, String to, String timeCol) {
        return changeStatuses(id, Set.of(from), to, timeCol);
    }

    private Map<String, Object> changeStatuses(Long id, Set<String> from, String to, String timeCol) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("SELECT * FROM wms_bill WHERE id=? AND deleted=0", id);
        if (rows.isEmpty()) {
            throw new BusinessException(BizCode.NOT_FOUND, "账单不存在：" + id);
        }
        ownerScopeGuard.assertOwnerAllowed(Long.valueOf(String.valueOf(rows.get(0).get("owner_id"))));
        int n = jdbcTemplate.update("UPDATE wms_bill SET status=?, " + timeCol
                        + "=NOW(), update_time=NOW() WHERE id=? AND status IN ("
                        + String.join(",", java.util.Collections.nCopies(from.size(), "?")) + ")",
                prepend(to, id, from));
        if (n == 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "账单状态不允许该操作（要求 " + from + "）");
        }
        return Map.of("id", String.valueOf(id), "status", to, "billNo", rows.get(0).get("bill_no"));
    }

    private static Object[] prepend(Object first, Object second, Set<String> rest) {
        List<Object> out = new ArrayList<>();
        out.add(first);
        out.add(second);
        out.addAll(rest);
        return out.toArray();
    }

    private Map<String, Object> reply(Map<String, Object> r, boolean duplicated) {
        Long id = Long.valueOf(String.valueOf(r.get("id")));
        List<Map<String, Object>> items = jdbcTemplate.queryForList(
                "SELECT id, fee_type, fee_name, calc_base, qty_days, unit_price, amount, source_ref FROM wms_bill_item WHERE bill_id=? AND deleted=0", id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("billNo", r.get("bill_no"));
        out.put("ownerId", String.valueOf(r.get("owner_id")));
        out.put("periodStart", String.valueOf(r.get("period_start")));
        out.put("periodEnd", String.valueOf(r.get("period_end")));
        out.put("status", r.get("status"));
        out.put("statusLabel", labelBillStatus(r.get("status")));
        out.put("totalAmount", r.get("total_amount"));
        out.put("items", items);
        out.put("duplicated", duplicated);
        List<Map<String, Object>> single = new ArrayList<>();
        single.add(out);
        refNameResolver.fillOwners(single, x -> asLong(x.get("ownerId")), (x, n) -> x.put("ownerName", n));
        return out;
    }

    private static String day(Object v) {
        if (v == null) return null;
        String s = String.valueOf(v);
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }

    private static String labelBillStatus(Object v) {
        return switch (v == null ? "" : String.valueOf(v)) {
            case "DRAFT" -> "草稿";
            case "CONFIRMED" -> "已确认";
            case "VOID" -> "已冲红";
            default -> String.valueOf(v == null ? "" : v);
        };
    }

    private static Long asLong(Object v) {
        if (v == null) return null;
        try { return Long.valueOf(String.valueOf(v).trim()); } catch (NumberFormatException e) { return null; }
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static LocalDate date(Object o) {
        if (o == null) return null;
        try {
            return LocalDate.parse(String.valueOf(o).substring(0, 10));
        } catch (DateTimeParseException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "日期格式应为 yyyy-MM-dd：" + o);
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }
}
