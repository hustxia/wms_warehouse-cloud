package com.wms_warehouse.common.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 接口权限点集中校验（V6.4 P0-3）。
 *
 * <p>映射来源：所有 {@link ApiPermContributor} bean（业务表生成 {@code XxxApiPerms}，
 * 基座自带 Flow/Pay 豁免清单）。用户 perms 从 sys_user_role→sys_role_menu.perms 加载，60s 缓存。
 * admin 角色（role_key=admin 或 id=1）直通。
 * <p>安全缺省 fail-closed：**映射缺失时读写都拒绝**（V2.0 F-08 起），只对显式只读白名单
 * （探活/OpenAPI/字典这类元信息接口）放行——存量升级后宁可补一次授权配置，也不能让
 * 未注册的接口继续裸奔。判断「有没有权限点」的口径：{@link #READ_ONLY_EXEMPT}。
 */
@Component
public class PermissionChecker {

    private static final long CACHE_TTL_MS = 60_000L;

    /**
     * 映射缺失时仍允许的只读元信息接口（V2.0 F-08）。
     *
     * <p>只放「看一眼不涉及业务数据」的接口；业务表的 GET 全部由生成的 XxxApiPerms 注册，
     * 没注册说明是新加的接口忘了配权限点，这种情况必须拒绝，让问题在联调阶段暴露。
     */
    private static final List<String> READ_ONLY_EXEMPT = List.of(
            "/health",
            "/actuator",
            "/v3/api-docs",
            "/swagger-ui",
            "/swagger-resources",
            "/error",
            "/auth/me",
            "/auth/info",
            "/system/dict",
            "/dict"
    );

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final Map<String, String> endpointPerms = new ConcurrentHashMap<>();
    private final Map<String, PermsCacheEntry> permsCache = new ConcurrentHashMap<>();

    public PermissionChecker(List<ApiPermContributor> contributors) {
        for (ApiPermContributor contributor : contributors) {
            endpointPerms.putAll(contributor.endpointPerms());
        }
    }

    public boolean check(HttpServletRequest request, String username) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (StringUtils.hasText(contextPath) && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        String method = request.getMethod().toUpperCase();
        String required = resolveRequired(method, path);
        if (required == null) {
            // 未注册映射：管理员直通（基座 sys 端点未注册权限点，超管必须可用）；
            // 普通用户读写都拒绝，只有只读元信息白名单例外（V2.0 F-08 收紧）
            if (hasPerm(permsOf(username), "*:*:*")) {
                return true;
            }
            return "GET".equals(method) && isReadOnlyExempt(path);
        }
        if (required.isEmpty()) {
            // 仅登录即可（基座能力豁免）
            return true;
        }
        return hasPerm(permsOf(username), required);
    }

    /** 只读元信息白名单判定：前缀相等或前缀加斜杠（/actuator/health 命中 /actuator） */
    private boolean isReadOnlyExempt(String path) {
        for (String prefix : READ_ONLY_EXEMPT) {
            if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    /** 先精确匹配，再按段通配（/{id} 段匹配任意一段） */
    private String resolveRequired(String method, String path) {
        String exact = endpointPerms.get(method + " " + path);
        if (exact != null) {
            return exact;
        }
        String[] actualSegs = path.split("/");
        for (Map.Entry<String, String> entry : endpointPerms.entrySet()) {
            String[] keySegs = entry.getKey().split(" ");
            if (keySegs.length != 2 || !keySegs[0].equals(method)) {
                continue;
            }
            if (segmentMatch(keySegs[1].split("/"), actualSegs)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean segmentMatch(String[] pattern, String[] actual) {
        if (pattern.length != actual.length) {
            return false;
        }
        for (int i = 0; i < pattern.length; i++) {
            String p = pattern[i];
            if (p.startsWith("{") && p.endsWith("}")) {
                if (actual[i].isEmpty()) {
                    return false;
                }
            } else if (!p.equals(actual[i])) {
                return false;
            }
        }
        return true;
    }

    /** perms 匹配：精确值、前缀通配（demo_fee:*）、超级通配（*:*:*） */
    private boolean hasPerm(Set<String> perms, String required) {
        if (perms.contains("*:*:*") || perms.contains(required)) {
            return true;
        }
        int i = required.lastIndexOf(':');
        return i > 0 && perms.contains(required.substring(0, i) + ":*");
    }

    private Set<String> permsOf(String username) {
        PermsCacheEntry cached = permsCache.get(username);
        long now = System.currentTimeMillis();
        if (cached != null && cached.expiredAt() > now) {
            return cached.perms();
        }
        Set<String> perms = loadPerms(username);
        permsCache.put(username, new PermsCacheEntry(perms, now + CACHE_TTL_MS));
        return perms;
    }

    private Set<String> loadPerms(String username) {
        List<Long> userIds = jdbcTemplate.queryForList(
                "SELECT id FROM sys_user WHERE username = ? AND deleted = 0", Long.class, username);
        if (userIds.isEmpty()) {
            return Set.of();
        }
        Integer admin = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM sys_user_role ur JOIN sys_role r ON r.id = ur.role_id "
                        + "WHERE ur.user_id = ? AND r.deleted = 0 AND (r.role_key = 'admin' OR r.id = 1)",
                Integer.class, userIds.get(0));
        if (admin != null && admin > 0) {
            return Set.of("*:*:*");
        }
        List<String> rows = jdbcTemplate.queryForList(
                "SELECT DISTINCT m.perms FROM sys_user_role ur "
                        + "JOIN sys_role_menu rm ON rm.role_id = ur.role_id "
                        + "JOIN sys_menu m ON m.id = rm.menu_id "
                        + "WHERE ur.user_id = ? AND m.deleted = 0 AND m.perms IS NOT NULL AND m.perms <> ''",
                String.class, userIds.get(0));
        return new HashSet<>(rows);
    }

    private record PermsCacheEntry(Set<String> perms, long expiredAt) {
    }
}
