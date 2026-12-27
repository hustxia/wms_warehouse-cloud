package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.2 打包称重与集货装车权限点（与 sys_menu wms:package:* / wms:load:* 同源） */
@Component
public class V32PackLoadApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /wms_package/page", "wms:package:list");
        m.put("POST /wms_package", "wms:package:add");
        m.put("POST /wms_package/{id}/weight", "wms:package:edit");
        m.put("POST /wms_package/{id}/label", "wms:package:edit");
        m.put("POST /wms_load_order/page", "wms:load:list");
        m.put("GET /wms_load_order/{id}/items", "wms:load:list");
        m.put("POST /wms_load_order", "wms:load:add");
        m.put("POST /wms_load_order/{id}/items", "wms:load:edit");
        m.put("POST /wms_load_order/{id}/seal", "wms:load:edit");
        m.put("POST /wms_load_order/{id}/ship", "wms:load:edit");
        m.put("POST /wms_outbound_order/pools", "wms:taskPool:list");
        m.put("POST /wms_outbound_order/{id}/priority", "wms:taskPool:edit");
        m.put("GET /wms_outbound_order/reports/fulfillment", "wms:report:list");
        m.put("GET /wms_outbound_order/reports/fulfillment/export", "wms:report:list");
        return m;
    }
}
