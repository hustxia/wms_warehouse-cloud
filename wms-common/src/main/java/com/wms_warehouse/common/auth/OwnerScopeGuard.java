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
 * V4.0 F-01/F-10：货主级数据权限守卫。
 *
 * <p>口径：后台系统态（无登录用户，例如补偿/内部调用）与 admin 角色直通全部货主；
 * 其他用户只可访问 {@code sys_user_owner} 明确授权的货主，无授权行即空集（fail-closed）。
 * 权限每次请求从库里实时加载，不做缓存，改授权立即生效。
 */
@Component
public class OwnerScopeGuard {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** 在 AuthContextFilter 中调用，把当前用户的货主范围写入 UserContext */
    public void loadScope(String username) {
        if (username == null || username.isBlank()) {
            UserContext.setOwnerAll(true);
            UserContext.setOwnerIds(Set.of());
            return;
        }
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM sys_user WHERE username = ? AND deleted = 0 LIMIT 1", Long.class, username);
        if (userIds.isEmpty()) {
            UserContext.setOwnerAll(false);
            UserContext.setOwnerIds(Set.of());
            return;
        }
        Long userId = userIds.get(0);
        Integer admin = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.role_key = 'admin' AND r.deleted = 0",
                Integer.class, userId);
        if (admin != null && admin > 0) {
            UserContext.setOwnerAll(true);
            UserContext.setOwnerIds(Set.of());
            return;
        }
        List<Long> ownerIds = jdbcTemplate.queryForList(
                "SELECT owner_id FROM sys_user_owner WHERE user_id = ? AND deleted = 0",
                Long.class, userId);
        UserContext.setOwnerAll(false);
        UserContext.setOwnerIds(ownerIds.isEmpty() ? Set.of() : Collections.unmodifiableSet(new LinkedHashSet<>(ownerIds)));
    }

    /** 写操作守卫：越权返回业务错误 code:40001，库存与流水不变 */
    public void assertOwnerAllowed(Long ownerId) {
        if (!UserContext.canAccessOwner(ownerId)) {
            throw new BusinessException(BizCode.FIELD_READONLY, "无权访问该货主资源");
        }
    }

    /** 查询守卫：越权返回 403 */
    public void assertQueryAllowed(Long ownerId) {
        if (!UserContext.canAccessOwner(ownerId)) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "无权访问该货主资源");
        }
    }

    /** 收窄查询条件：返回当前用户允许访问的货主；超管返回 null 表示不限制 */
    public Set<Long> allowedOrNull() {
        return UserContext.allowedOwnerIdsOrNull();
    }
}
