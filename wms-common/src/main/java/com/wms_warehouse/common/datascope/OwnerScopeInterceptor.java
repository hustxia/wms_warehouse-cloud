package com.wms_warehouse.common.datascope;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.wms_warehouse.common.context.UserContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.delete.Delete;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.Select;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * V4.1 F-06：单据级货主隔离（SQL 改写，与 {@link DataScopeInterceptor} 同款模式）。
 *
 * <p>为什么放在 SQL 层而不是逐个改控制器：入库/出库等生成式 CRUD 控制器重新生成会覆盖手写区，
 * 拦截器统一收口后，列表、详情、导出、修改、删除一次覆盖，生成器重跑不丢隔离。
 *
 * <p>口径（与 {@code OwnerScopeGuard} 同一份来源 {@code UserContext}）：
 * <ul>
 *   <li>无登录态（定时任务、内部调用）与 {@code admin}（{@code ownerAll=true}）直通；</li>
 *   <li>其余用户只可见 {@code sys_user_owner} 授权的货主：追加 {@code <限定名>.owner_id IN (...)}；</li>
 *   <li>授权集合为空 → 追加 {@code 1 = 0}（fail-closed，不返回任何行）；</li>
 *   <li>仅改写顶层 {@code PlainSelect}、{@code UPDATE}、{@code DELETE}；INSERT 不改写。</li>
 * </ul>
 *
 * <p>解析失败只告警不改写，避免一条非常规 SQL 让整个接口 500（与 DataScopeInterceptor 同口径）。
 */
public class OwnerScopeInterceptor implements InnerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(OwnerScopeInterceptor.class);

    /**
     * 已登记带 {@code owner_id} 的业务表（单一静态清单；只放小写表名）。
     * 不在清单的 wms_wave / wms_load_order / wms_stocktake_* 跨货主混装，V4.1 明确不做（需求 §7）。
     */
    public static final Set<String> TABLES = Set.of(
            // 主库 wms_warehouse
            "wms_inbound_order", "wms_inbound_order_item", "wms_receipt_record", "wms_putaway_task",
            "wms_outbound_order", "wms_outbound_order_item", "wms_pick_task", "wms_package", "wms_shipment",
            "wms_inventory_adjust", "wms_bill", "wms_bill_item", "wms_billing_rule", "wms_qc_hold",
            "wms_putaway_advice", "wms_outbox_message", "wms_dead_letter", "wms_sn_registry",
            "wms_api_app", "wms_api_call_log",
            // 库存库 wms_inventory
            "wms_inventory", "wms_inventory_txn", "wms_transfer_order", "wms_allocation", "wms_inventory_lock",
            "wms_wh_transfer", "wms_transit_stock", "wms_transfer_diff");

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter,
                            RowBounds rowBounds, ResultHandler resultHandler, BoundSql boundSql) {
        rewrite(boundSql);
    }

    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer timeout) {
        rewrite(sh.getBoundSql());
    }

    private void rewrite(BoundSql boundSql) {
        if (boundSql == null) {
            return;
        }
        // 后台系统态（无登录用户）与超管直通；注意这里与 DataScopeInterceptor 的「有 userId 才过滤」方向相反，
        // 货主隔离是 fail-closed：只要不是超管/系统态，就按授权集合收窄。
        if (UserContext.getUsername() == null || UserContext.isOwnerAll()) {
            return;
        }
        String sql = boundSql.getSql();
        if (sql == null || sql.isBlank()) {
            return;
        }
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            boolean changed = false;
            if (stmt instanceof Select select && select.getSelectBody() instanceof PlainSelect ps
                    && ps.getFromItem() instanceof Table table) {
                Expression cond = condition(table);
                if (cond != null) {
                    ps.setWhere(and(ps.getWhere(), cond));
                    changed = true;
                }
            } else if (stmt instanceof Update update) {
                Expression cond = condition(update.getTable());
                if (cond != null) {
                    update.setWhere(and(update.getWhere(), cond));
                    changed = true;
                    // 非超管不得经通用修改接口把单据「过户」给别的货主：从 SET 子句里摘掉 owner_id 赋值
                    changed |= stripOwnerAssignment(update);
                }
            } else if (stmt instanceof Delete delete) {
                Expression cond = condition(delete.getTable());
                if (cond != null) {
                    delete.setWhere(and(delete.getWhere(), cond));
                    changed = true;
                }
            }
            if (changed) {
                PluginUtils.mpBoundSql(boundSql).sql(stmt.toString());
            }
        } catch (Exception e) {
            log.warn("货主隔离改写失败，已放行原 SQL：{}", e.getMessage());
        }
    }

    private Expression condition(Table table) {
        if (table == null || table.getName() == null) {
            return null;
        }
        if (!TABLES.contains(table.getName().replace("`", "").toLowerCase())) {
            return null;
        }
        Set<Long> allowed = UserContext.getOwnerIds();
        if (allowed == null || allowed.isEmpty()) {
            return parse("1 = 0");
        }
        // 有别名必须用别名限定（FROM t alias 里写 t.col 在 MySQL 会报 Unknown column）
        String qualifier = table.getAlias() != null && table.getAlias().getName() != null
                ? table.getAlias().getName() : table.getName().replace("`", "");
        String list = allowed.stream().map(String::valueOf).collect(Collectors.joining(", "));
        return parse(qualifier + ".owner_id IN (" + list + ")");
    }

    private Expression parse(String expr) {
        try {
            return CCJSqlParserUtil.parseCondExpression(expr);
        } catch (Exception e) {
            throw new IllegalStateException("货主隔离条件解析失败：" + expr, e);
        }
    }

    private Expression and(Expression where, Expression cond) {
        return where == null ? cond : new AndExpression(where, cond);
    }

    private boolean stripOwnerAssignment(Update update) {
        if (update.getUpdateSets() == null) {
            return false;
        }
        boolean stripped = false;
        for (var set : update.getUpdateSets()) {
            boolean removed = set.getColumns().removeIf(c ->
                    c.getColumnName() != null && "owner_id".equalsIgnoreCase(c.getColumnName().replace("`", "")));
            stripped |= removed;
        }
        update.getUpdateSets().removeIf(set -> set.getColumns() == null || set.getColumns().isEmpty());
        return stripped;
    }
}
