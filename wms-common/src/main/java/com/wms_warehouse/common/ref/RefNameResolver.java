package com.wms_warehouse.common.ref;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 关联字段名称回填：把单据里的 id 外键批量翻译成业务名称，供列表 / 详情返回。
 *
 * <p>基础资料（仓库 / 货主 / SKU / 库位 / 库区 / 供应商 / 客户）都在主库，
 * 各业务服务默认数据源即主库；网关没有数据源，因此用 {@link ObjectProvider} 延迟取
 * {@link JdbcTemplate}，避免网关启动时因缺少数据源而失败。</p>
 */
@Component
public class RefNameResolver {

    private final ObjectProvider<JdbcTemplate> jdbcProvider;

    public RefNameResolver(ObjectProvider<JdbcTemplate> jdbcProvider) {
        this.jdbcProvider = jdbcProvider;
    }

    public <T> void fillWarehouses(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, warehouse_name FROM wms_warehouse WHERE deleted = 0 AND id IN (%s)"));
    }

    public <T> void fillOwners(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, owner_name FROM wms_owner WHERE deleted = 0 AND id IN (%s)"));
    }

    /** SKU 显示「编码 名称」，编码为空时退回名称 */
    public <T> void fillSkus(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter, ids -> {
            JdbcTemplate jdbc = jdbc();
            if (jdbc == null) {
                return Collections.emptyMap();
            }
            String sql = String.format(
                    "SELECT id, sku_code, sku_name FROM wms_sku WHERE deleted = 0 AND id IN (%s)",
                    placeholders(ids.size()));
            Map<Long, String> result = new HashMap<>();
            jdbc.query(sql, (RowCallbackHandler) rs -> {
                String code = rs.getString(2);
                String name = rs.getString(3);
                result.put(rs.getLong(1), label(code, name));
            }, ids.toArray());
            return result;
        });
    }

    public <T> void fillLocations(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, location_code FROM wms_location WHERE deleted = 0 AND id IN (%s)"));
    }

    public <T> void fillZones(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, zone_name FROM wms_zone WHERE deleted = 0 AND id IN (%s)"));
    }

    public <T> void fillSuppliers(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, supplier_name FROM wms_supplier WHERE deleted = 0 AND id IN (%s)"));
    }

    public <T> void fillCustomers(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, customer_name FROM wms_customer WHERE deleted = 0 AND id IN (%s)"));
    }

    /** 作业员等系统用户：优先昵称，缺省登录名 */
    public <T> void fillUsers(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter) {
        fill(rows, idGetter, setter,
                ids -> load(ids, "SELECT id, COALESCE(NULLIF(nickname, ''), username) FROM sys_user WHERE deleted = 0 AND id IN (%s)"));
    }

    private <T> void fill(Collection<T> rows, Function<T, Long> idGetter, BiConsumer<T, String> setter,
                          Function<Set<Long>, Map<Long, String>> loader) {
        if (rows == null || rows.isEmpty()) {
            return;
        }
        Set<Long> ids = new HashSet<>();
        for (T row : rows) {
            Long id = idGetter.apply(row);
            if (id != null) {
                ids.add(id);
            }
        }
        if (ids.isEmpty()) {
            return;
        }
        Map<Long, String> names = loader.apply(ids);
        for (T row : rows) {
            Long id = idGetter.apply(row);
            if (id != null) {
                // 主数据缺失/已删时退回原 id，避免页面出现空白列（演示数据存在悬空外键）
                String name = names.get(id);
                setter.accept(row, name == null || name.isBlank() ? String.valueOf(id) : name);
            }
        }
    }

    private Map<Long, String> load(Set<Long> ids, String sqlTemplate) {
        JdbcTemplate jdbc = jdbc();
        if (jdbc == null) {
            return Collections.emptyMap();
        }
        String sql = String.format(sqlTemplate, placeholders(ids.size()));
        Map<Long, String> result = new HashMap<>();
        jdbc.query(sql, (RowCallbackHandler) rs -> result.put(rs.getLong(1), rs.getString(2)), ids.toArray());
        result.values().removeIf(Objects::isNull);
        return result;
    }

    private static String placeholders(int size) {
        return java.util.stream.IntStream.range(0, size).mapToObj(i -> "?").collect(Collectors.joining(","));
    }

    private static String label(String code, String name) {
        String c = code == null ? "" : code.trim();
        String n = name == null ? "" : name.trim();
        if (c.isEmpty()) {
            return n.isEmpty() ? null : n;
        }
        return n.isEmpty() ? c : c + " " + n;
    }

    private JdbcTemplate jdbc() {
        return jdbcProvider.getIfAvailable();
    }
}
