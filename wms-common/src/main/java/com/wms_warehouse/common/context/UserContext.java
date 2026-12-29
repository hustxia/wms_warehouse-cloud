package com.wms_warehouse.common.context;

/**
 * 当前登录用户上下文（ThreadLocal）
 * 由鉴权过滤器写入，业务代码只读。
 */
public class UserContext {

    private static final ThreadLocal<Long> USER_ID_HOLDER = new ThreadLocal<>();

    private static final ThreadLocal<String> USERNAME_HOLDER = new ThreadLocal<>();

    private static final ThreadLocal<String> DATA_SCOPE_HOLDER = new ThreadLocal<>();

    private static final ThreadLocal<Long> DEPT_ID_HOLDER = new ThreadLocal<>();

    /** V4.0 F-01：当前用户被授权的货主集合；空集表示无业务货主权限（fail-closed） */
    private static final ThreadLocal<java.util.Set<Long>> OWNER_IDS_HOLDER = new ThreadLocal<>();

    /** V4.0 F-01：超管/后台系统态直通全部货主 */
    private static final ThreadLocal<Boolean> OWNER_ALL_HOLDER = new ThreadLocal<>();

    public static void setUserId(Long userId) {
        USER_ID_HOLDER.set(userId);
    }

    public static Long getUserId() {
        return USER_ID_HOLDER.get();
    }

    public static void setUsername(String username) {
        USERNAME_HOLDER.set(username);
    }

    public static String getUsername() {
        return USERNAME_HOLDER.get();
    }

    /**
     * 数据权限范围：all / dept / self。
     * 未显式设置时按 self 兜底——漏配宁严不松，不能因为没设置就看到全量。
     */
    public static String getDataScope() {
        String scope = DATA_SCOPE_HOLDER.get();
        return scope == null || scope.isBlank() ? "self" : scope;
    }

    public static void setDataScope(String dataScope) {
        DATA_SCOPE_HOLDER.set(dataScope);
    }

    public static void setDeptId(Long deptId) {
        DEPT_ID_HOLDER.set(deptId);
    }

    public static Long getDeptId() {
        return DEPT_ID_HOLDER.get();
    }

    public static void setOwnerIds(java.util.Set<Long> ownerIds) {
        OWNER_IDS_HOLDER.set(ownerIds == null ? java.util.Set.of() : ownerIds);
    }

    public static java.util.Set<Long> getOwnerIds() {
        java.util.Set<Long> ids = OWNER_IDS_HOLDER.get();
        return ids == null ? java.util.Set.of() : ids;
    }

    public static void setOwnerAll(boolean all) {
        OWNER_ALL_HOLDER.set(all);
    }

    public static boolean isOwnerAll() {
        Boolean b = OWNER_ALL_HOLDER.get();
        return Boolean.TRUE.equals(b);
    }

    /** 是否有权访问指定货主：后台系统态/超管直通，其余按授权集合判定 */
    public static boolean canAccessOwner(Long ownerId) {
        if (ownerId == null) {
            return false;
        }
        if (USERNAME_HOLDER.get() == null || isOwnerAll()) {
            return true;
        }
        return getOwnerIds().contains(ownerId);
    }

    /** 当前用户可见的货主集合；返回 null 表示不限制（超管/后台系统态） */
    public static java.util.Set<Long> allowedOwnerIdsOrNull() {
        if (USERNAME_HOLDER.get() == null || isOwnerAll()) {
            return null;
        }
        return getOwnerIds();
    }

    public static void clear() {
        USER_ID_HOLDER.remove();
        USERNAME_HOLDER.remove();
        DATA_SCOPE_HOLDER.remove();
        DEPT_ID_HOLDER.remove();
        OWNER_IDS_HOLDER.remove();
        OWNER_ALL_HOLDER.remove();
    }
}
