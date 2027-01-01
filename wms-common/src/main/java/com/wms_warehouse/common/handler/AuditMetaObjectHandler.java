package com.wms_warehouse.common.handler;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Set;

/**
 * MyBatis-Plus 审计字段自动填充
 * createTime/updateTime 由 DB 默认值兜底，这里显式填充保证实体回写；
 * createBy/updateBy 从当前登录用户上下文取，未登录为 null。
 */
@Component
public class AuditMetaObjectHandler implements MetaObjectHandler {

    @Override
    public void insertFill(MetaObject metaObject) {
        LocalDateTime now = LocalDateTime.now();
        this.strictInsertFill(metaObject, "createTime", LocalDateTime.class, now);
        this.strictInsertFill(metaObject, "updateTime", LocalDateTime.class, now);
        String operator = UserContext.getUserId() != null
                ? String.valueOf(UserContext.getUserId()) : UserContext.getUsername();
        if (operator != null) {
            this.strictInsertFill(metaObject, "createBy", String.class, operator);
            this.strictInsertFill(metaObject, "updateBy", String.class, operator);
        }
        fillOwner(metaObject);
    }

    /**
     * V4.1 F-06：单据写入时确定货主归属（只对实体带 {@code ownerId} 字段的表生效，例如入库/出库主单与明细）。
     *
     * <ul>
     *   <li>无登录态 / admin（ownerAll）：不处理（admin 可显式指定任意货主，未填则保持 NULL 由超管可见）；</li>
     *   <li>非超管显式传了未授权货主：抛 40001，拒绝为他人建单；</li>
     *   <li>非超管未填且只有一个授权货主：自动带入该货主；多货主时无法判断，保持 NULL（该行对本人也不可见）。</li>
     * </ul>
     * 业务服务里显式赋值的（收货记录/上架/拣货/发货等）优先，不被这里覆盖。
     */
    private void fillOwner(MetaObject metaObject) {
        if (!metaObject.hasSetter("ownerId")) {
            return;
        }
        if (UserContext.getUsername() == null || UserContext.isOwnerAll()) {
            return;
        }
        Object current = getFieldValByName("ownerId", metaObject);
        if (current != null) {
            if (!UserContext.canAccessOwner(((Number) current).longValue())) {
                throw new BusinessException(BizCode.FIELD_READONLY, "无权为其他货主创建单据");
            }
            return;
        }
        Set<Long> allowed = UserContext.getOwnerIds();
        if (allowed != null && allowed.size() == 1) {
            setFieldValByName("ownerId", allowed.iterator().next(), metaObject);
        }
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        this.strictUpdateFill(metaObject, "updateTime", LocalDateTime.class, LocalDateTime.now());
        String operator = UserContext.getUserId() != null
                ? String.valueOf(UserContext.getUserId()) : UserContext.getUsername();
        if (operator != null) {
            this.strictUpdateFill(metaObject, "updateBy", String.class, operator);
        }
    }
}
