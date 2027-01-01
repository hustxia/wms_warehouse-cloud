package com.wms_warehouse.common.config;

import com.baomidou.mybatisplus.annotation.DbType;
import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.PaginationInnerInterceptor;
import com.wms_warehouse.common.audit.AuditStampInterceptor;
import com.wms_warehouse.common.datascope.DataScopeInterceptor;
import com.wms_warehouse.common.datascope.OwnerScopeInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置：注册数据权限与分页拦截器
 *
 * <p>分页拦截器必须注册：缺了它 {@code service.page(page, wrapper)} 只做 limit 不做 count，
 * 返回的 {@code Page.total} 恒为 0——前端分页器算不出总页数。
 *
 * <p>数据权限拦截器放在分页之前：先缩小可见范围再 count，
 * 否则不该看到的行也会被算进总数。
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        // V4.1 F-06：货主隔离在数据权限之前 —— 先按货主收窄可见单据，再按本人/部门收窄
        interceptor.addInnerInterceptor(new OwnerScopeInterceptor());
        interceptor.addInnerInterceptor(new DataScopeInterceptor());
        // 审计字段自动填充：INSERT 补创建人/创建时间，UPDATE 补修改人/修改时间（SQL 已显式写入则不覆盖）
        interceptor.addInnerInterceptor(new AuditStampInterceptor());
        PaginationInnerInterceptor pagination = new PaginationInnerInterceptor(DbType.MYSQL);
        // 单页上限，防止前端传 pageSize=999999 拖垮库
        pagination.setMaxLimit(500L);
        interceptor.addInnerInterceptor(pagination);
        return interceptor;
    }
}
