package com.wms_warehouse.common.audit;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.inner.InnerInterceptor;
import com.wms_warehouse.common.context.UserContext;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.ItemsList;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.statement.Statement;
import net.sf.jsqlparser.statement.insert.Insert;
import net.sf.jsqlparser.statement.update.Update;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 审计字段自动填充拦截器（修复「新增自动录入创建人/创建时间，修改自动录入修改人/修改时间」）。
 *
 * <p>所有生成 Controller 与手写 Service 的 INSERT/UPDATE 统一经此补列：
 * <ul>
 *   <li>INSERT：缺则补 {@code create_by=当前登录人}、{@code create_time=NOW()}、
 *       {@code created_at=NOW()}、{@code update_by=当前登录人}、{@code update_time=NOW()}、{@code updated_at=NOW()}；</li>
 *   <li>UPDATE：缺则补 {@code update_by=当前登录人}、{@code update_time=NOW()}、{@code updated_at=NOW()}；</li>
 *   <li>只补表实际存在且 SQL 未显式提供的列，不覆盖业务代码显式写入的审计值；</li>
 *   <li>列集合由原生 JDBC 查 {@code information_schema.columns} 并缓存，不经过 MyBatis，避免递归拦截。</li>
 * </ul>
 */
public class AuditStampInterceptor implements InnerInterceptor {

    private static final Set<String> INSERT_COLS = Set.of(
            "create_by", "create_time", "created_at", "update_by", "update_time", "updated_at");
    private static final Set<String> UPDATE_COLS = Set.of("update_by", "update_time", "updated_at");

    private final ConcurrentHashMap<String, Map<String, String>> columnsCache = new ConcurrentHashMap<>();

    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer timeout) {
        BoundSql boundSql = sh.getBoundSql();
        String sql = boundSql.getSql();
        if (sql == null || sql.isBlank()) {
            return;
        }
        try {
            Statement stmt = CCJSqlParserUtil.parse(sql);
            String newSql = null;
            if (stmt instanceof Insert insert) {
                newSql = fillInsert(insert, connection);
            } else if (stmt instanceof Update update) {
                newSql = fillUpdate(update, connection);
            }
            if (newSql != null) {
                PluginUtils.mpBoundSql(boundSql).sql(newSql);
            }
        } catch (Exception ignored) {
            // 非标准/不可解析 SQL 放行原句，不能因审计补列阻断业务
        }
    }

    private String fillInsert(Insert insert, Connection connection) {
        if (insert.getTable() == null || insert.getColumns() == null || !(insert.getItemsList() instanceof ExpressionList items)) {
            return null;
        }
        List<Column> cols = insert.getColumns();
        // 仅处理单组 VALUES；多组 VALUES 的列数对齐复杂，交给业务 SQL 显式书写
        if (cols.isEmpty() || items.getExpressions().size() != cols.size()
                || items.getExpressions().stream().anyMatch(e -> e.toString().contains("("))) {
            return null;
        }
        Map<String, String> existing = auditColumns(connection, insert.getTable());
        if (existing.isEmpty()) {
            return null;
        }
        List<Column> newCols = new ArrayList<>(cols);
        List<Expression> newExprs = new ArrayList<>(items.getExpressions());
        boolean changed = false;
        for (String col : new String[]{"create_by", "create_time", "created_at", "update_by", "update_time", "updated_at"}) {
            if (!INSERT_COLS.contains(col) || !existing.containsKey(col) || hasColumn(cols, col)) {
                continue;
            }
            newCols.add(new Column(col));
            newExprs.add(expressionFor(col, existing.get(col)));
            changed = true;
        }
        if (!changed) {
            return null;
        }
        // 用 addColumns / 直接追加表达式，避免 4.6 的 setColumns 与内部字段不同步
        for (int i = cols.size(); i < newCols.size(); i++) {
            insert.addColumns(newCols.get(i));
        }
        for (int i = items.getExpressions().size(); i < newExprs.size(); i++) {
            items.getExpressions().add(newExprs.get(i));
        }
        return insert.toString();
    }

    private String fillUpdate(Update update, Connection connection) {
        if (update.getTable() == null || update.getColumns() == null || update.getColumns().isEmpty()) {
            return null;
        }
        Map<String, String> existing = auditColumns(connection, update.getTable());
        if (existing.isEmpty()) {
            return null;
        }
        List<Column> cols = new ArrayList<>(update.getColumns());
        boolean changed = false;
        for (String col : new String[]{"update_by", "update_time", "updated_at"}) {
            if (!UPDATE_COLS.contains(col) || !existing.containsKey(col) || hasColumn(cols, col)) {
                continue;
            }
            // 坑：JSqlParser 4.6 的 Update 内部以 updateSets 为准，setColumns/setExpressions
            // 会把新增列错位打印成 "SET col1, col2, col3 = v1, v2, v3"；必须走 addUpdateSet。
            update.addUpdateSet(new Column(col), expressionFor(col, existing.get(col)));
            changed = true;
        }
        return changed ? update.toString() : null;
    }

    private static Expression expressionFor(String column, String dataType) {
        if (column.endsWith("_by")) {
            // 全库实体 BaseEntity.createBy/updateBy 都是 Long；无论表列是 bigint 还是
            // varchar，都必须写数字用户 id（varchar 列写其字符串形式），
            // 否则 MyBatis LongTypeHandler 读回 'admin' 会抛
            // "Cannot determine value type from string 'admin'"（坑库 #83）
            Long uid = UserContext.getUserId();
            if (uid == null) {
                return new net.sf.jsqlparser.expression.NullValue();
            }
            return isNumericType(dataType)
                    ? new net.sf.jsqlparser.expression.LongValue(uid)
                    : new StringValue(String.valueOf(uid));
        }
        try {
            return CCJSqlParserUtil.parseExpression("NOW()");
        } catch (Exception e) {
            Function now = new Function();
            now.setName("NOW");
            return now;
        }
    }

    private static boolean isNumericType(String dataType) {
        if (dataType == null) return false;
        String t = dataType.toLowerCase(Locale.ROOT);
        return t.contains("int") || t.contains("decimal") || t.contains("numeric")
                || t.contains("float") || t.contains("double");
    }

    private static boolean hasColumn(List<Column> columns, String name) {
        for (Column c : columns) {
            String n = c.getColumnName();
            if (n != null && name.equalsIgnoreCase(n.replace("`", ""))) {
                return true;
            }
        }
        return false;
    }

    private Map<String, String> auditColumns(Connection connection, net.sf.jsqlparser.schema.Table table) {
        String raw = table.getName() == null ? "" : table.getName().replace("`", "").toLowerCase(Locale.ROOT);
        if (raw.isEmpty()) {
            return Map.of();
        }
        String schema = table.getSchemaName() == null ? "" : table.getSchemaName().replace("`", "");
        String key = schema + "." + raw;
        Map<String, String> cached = columnsCache.get(key);
        if (cached != null) {
            return cached;
        }
        Map<String, String> cols = new java.util.LinkedHashMap<>();
        String sql = schema.isEmpty()
                ? "SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = ?"
                : "SELECT column_name, data_type FROM information_schema.columns WHERE table_schema = ? AND table_name = ?";
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            if (schema.isEmpty()) {
                ps.setString(1, raw);
            } else {
                ps.setString(1, schema);
                ps.setString(2, raw);
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String col = rs.getString(1);
                    if (col != null && INSERT_COLS.contains(col.toLowerCase(Locale.ROOT))) {
                        cols.put(col.toLowerCase(Locale.ROOT), rs.getString(2));
                    }
                }
            }
        } catch (Exception ignored) {
            return Map.of();
        }
        columnsCache.put(key, cols);
        return cols;
    }
}
