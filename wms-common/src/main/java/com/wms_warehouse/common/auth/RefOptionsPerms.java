package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * 主数据下拉选项接口权限映射：空串表示「仅需登录即可」，属只读元信息。
 *
 * <p>不进 fail-closed 拒绝名单的原因：所有已登录用户填写单据时都需要选择仓库/货主/SKU/库位，
 * 且该接口只返回主数据表（不含业务单据与库存量）。写入范围仍由数据权限拦截器控制。
 */
@Component
public class RefOptionsPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        return Map.of("GET /wms_master/ref-options", "");
    }
}
