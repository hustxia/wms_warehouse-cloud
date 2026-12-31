package com.wms_warehouse.common.auth;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.ResultCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * V5.3 M2-2：用户级仓库数据权限守卫（在货主维度之上再叠一层仓库范围）。
 *
 * <p>口径：后台系统态（无登录用户）与 admin 角色直通全部仓库（返回 null）；
 * 其他用户在 {@code sys_user_warehouse} 无授权行即空集（fail-closed）。每次调用实时查库，改授权立即生效。
 * 本轮先覆盖 V5.3 全部带 warehouseId 的端点；存量端点保持原口径不动（避免破坏既有 4297 条断言）。
 */
@Component
public class WarehouseScopeGuard {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 当前用户允许的仓库集合；null 表示不限制（系统态或 admin） */
    public Set<Long> allowedOrNull() {
        String username = UserContext.getUsername();
        if (username == null || username.isBlank()) {
            return null;
        }
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM sys_user WHERE username = ? AND deleted = 0 LIMIT 1", Long.class, username);
        if (userIds.isEmpty()) {
            return Set.of();
        }
        Long userId = userIds.get(0);
        Integer admin = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.role_key = 'admin' AND r.deleted = 0",
                Integer.class, userId);
        if (admin != null && admin > 0) {
            return null;
        }
        List<Long> whs = jdbcTemplate.queryForList(
                "SELECT warehouse_id FROM sys_user_warehouse WHERE user_id = ? AND deleted = 0",
                Long.class, userId);
        return whs.isEmpty() ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(whs));
    }

    public boolean canAccess(Long warehouseId) {
        Set<Long> allowed = allowedOrNull();
        if (allowed == null) return true;
        return warehouseId != null && allowed.contains(warehouseId);
    }

    /** 查询守卫：越权返回 403 */
    public void assertQueryWarehouse(Long warehouseId) {
        if (warehouseId == null) return;
        if (!canAccess(warehouseId)) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "无权访问该仓库数据");
        }
    }

    /** 写入守卫：越权返回业务错误 code:40001 */
    public void assertWriteWarehouse(Long warehouseId) {
        if (warehouseId == null) return;
        if (!canAccess(warehouseId)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "无权操作该仓库数据");
        }
    }

    /** 列表收窄：请求显式传了仓库就校验它；没传且有范围限制时返回授权集合（空集应直接拒查询） */
    public Set<Long> scopeFilter(Long requestedWarehouseId, boolean query) {
        Set<Long> allowed = allowedOrNull();
        if (requestedWarehouseId != null) {
            if (query) assertQueryWarehouse(requestedWarehouseId);
            else assertWriteWarehouse(requestedWarehouseId);
            return Set.of(requestedWarehouseId);
        }
        return allowed;
    }
}
