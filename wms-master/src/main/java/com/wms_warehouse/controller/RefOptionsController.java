package com.wms_warehouse.controller;

import com.wms_warehouse.common.auth.ApiPermContributor;
import com.wms_warehouse.common.result.Result;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 主数据下拉选项统一入口（修复「录入信息/管理信息表单只显示外键 id」）。
 *
 * <p>列表已由 {@code RefNameResolver} 回填业务名称，但新增/编辑弹窗仍用数字输入框填外键，
 * 本接口一次性返回全部主数据选项，前端用 {@code <ref-select>} 统一渲染 el-select，
 * 保证「列表显示名称 = 表单下拉选择名称」同源。
 *
 * <p>权限点见 {@link RefOptionsPerms}：仅需登录（空串），属只读元信息，
 * 不暴露业务单据；实际写入仍由 {@code OwnerScopeInterceptor}/{@code DataScopeInterceptor} 校验范围。
 */
@RestController
public class RefOptionsController {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @GetMapping("/wms_master/ref-options")
    public Result<Map<String, Object>> options() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("warehouses", query("SELECT id, warehouse_name FROM wms_warehouse WHERE deleted = 0 ORDER BY id"));
        data.put("owners", query("SELECT id, owner_name FROM wms_owner WHERE deleted = 0 ORDER BY id"));
        // 与 RefNameResolver.fillSkus 口径一致：SKU 显示「编码 名称」
        data.put("skus", query("SELECT id, sku_code, sku_name FROM wms_sku WHERE deleted = 0 ORDER BY id"));
        data.put("locations", query("SELECT id, location_code FROM wms_location WHERE deleted = 0 ORDER BY id"));
        data.put("zones", query("SELECT id, zone_name FROM wms_zone WHERE deleted = 0 ORDER BY id"));
        data.put("suppliers", query("SELECT id, supplier_name FROM wms_supplier WHERE deleted = 0 ORDER BY id"));
        data.put("customers", query("SELECT id, customer_name FROM wms_customer WHERE deleted = 0 ORDER BY id"));
        data.put("users", query("SELECT id, COALESCE(NULLIF(nickname, ''), username) FROM sys_user WHERE deleted = 0 ORDER BY id"));
        return Result.ok(data);
    }

    private List<Map<String, Object>> query(String sql) {
        return jdbcTemplate.query(sql, rs -> {
            List<Map<String, Object>> rows = new ArrayList<>();
            while (rs.next()) {
                Map<String, Object> row = new LinkedHashMap<>();
                // 与 LongIdJacksonConfig 口径一致：ID 全程字符串，否则 el-select 的 number 选项
                // 匹配不上表单里的字符串外键，回显裸数字
                row.put("id", String.valueOf(rs.getLong(1)));
                String label = rs.getString(2);
                if (rs.getMetaData().getColumnCount() >= 3) {
                    String extra = rs.getString(3);
                    if (extra != null && !extra.isBlank()) {
                        label = (label == null || label.isBlank()) ? extra : label + " " + extra;
                    }
                }
                row.put("label", label == null || label.isBlank() ? String.valueOf(rs.getLong(1)) : label);
                rows.add(row);
            }
            return rows;
        });
    }
}
