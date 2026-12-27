package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.2 月台与预约权限点（与 sys_menu wms:dock:* / wms:appointment:* 同源） */
@Component
public class V32DockApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /wms_dock/page", "wms:dock:list");
        m.put("POST /wms_dock", "wms:dock:add");
        m.put("PUT /wms_dock", "wms:dock:edit");
        m.put("POST /wms_dock/{id}/{status}", "wms:dock:edit");
        m.put("POST /wms_receipt_appointment/page", "wms:appointment:list");
        m.put("POST /wms_receipt_appointment", "wms:appointment:add");
        m.put("POST /wms_receipt_appointment/{id}/{action}", "wms:appointment:edit");
        return m;
    }
}
