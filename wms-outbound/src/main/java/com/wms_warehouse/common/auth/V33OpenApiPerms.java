package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.3 F-01/F-02：开放接口配置与回传任务端点权限点（与 sys_menu wms:openApp:* 同源）。 */
@Component
public class V33OpenApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /wms_open_app/page", "wms:openApp:list");
        m.put("GET /wms_open_app/options", "wms:openApp:list");
        m.put("GET /wms_open_app/{id}", "wms:openApp:list");
        m.put("POST /wms_open_app", "wms:openApp:add");
        m.put("PUT /wms_open_app", "wms:openApp:edit");
        m.put("DELETE /wms_open_app/{id}", "wms:openApp:remove");
        m.put("POST /wms_open_app/{id}/reset-secret", "wms:openApp:edit");
        m.put("POST /wms_open_app/callback/page", "wms:openApp:list");
        m.put("POST /wms_open_app/callback/retry/{id}", "wms:openApp:edit");
        m.put("POST /wms_open_app/map/page", "wms:openApp:list");
        return m;
    }
}
