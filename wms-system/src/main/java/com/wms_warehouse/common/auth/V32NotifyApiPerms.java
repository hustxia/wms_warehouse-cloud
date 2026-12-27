package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.2 站内通知权限点（与 sys_menu.perms wms:notify:* 同源） */
@Component
public class V32NotifyApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /notify/page", "wms:notify:list");
        m.put("GET /notify/unread-count", "wms:notify:list");
        m.put("POST /notify/{id}/read", "wms:notify:edit");
        m.put("POST /notify/read-all", "wms:notify:edit");
        return m;
    }
}
