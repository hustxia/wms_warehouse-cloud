package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V8.0 出库侧权限点（与 sys_menu 840803 的 perms 同源）。
 *
 * <p>权限点缺失即 fail-closed（{@link PermissionChecker} 未注册映射的端点对非超管一律拒绝），
 * 因此本文件必须覆盖 {@code V80OutboundSnController} 的全部端点。
 */
@Component
public class V80OutboundApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /wms_outbound_order/v80/sn/allocate", "wms:v8:sn");
        m.put("POST /wms_outbound_order/v80/sn/verify", "wms:v8:sn");
        m.put("GET /wms_outbound_order/v80/sn/list", "wms:v8:sn");
        return m;
    }
}
