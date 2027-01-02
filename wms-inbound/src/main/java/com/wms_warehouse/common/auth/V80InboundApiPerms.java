package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V8.0 入库侧权限点（与 sys_menu 840802 的 perms 同源）。
 *
 * <p>权限点缺失即 fail-closed（{@link PermissionChecker} 未注册映射的端点对非超管一律拒绝），
 * 因此本文件必须覆盖 {@code V80InboundPackController} 的全部端点。
 */
@Component
public class V80InboundApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("GET /wms_receipt_record/v80/pack/conv", "wms:v8:pack");
        m.put("POST /wms_receipt_record/v80/pack/preview", "wms:v8:pack");
        return m;
    }
}
