package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.2 F-11/F-12：运营报表与看板端点权限点（与 sys_menu wms:report:* / wms:dashboard:* 同源） */
@Component
public class V32ReportApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("GET /wms_inventory/reports/location-utilization", "wms:report:list");
        m.put("GET /wms_inventory/reports/location-utilization/export", "wms:report:list");
        // V3.3 F-05 库区维度
        m.put("GET /wms_inventory/reports/location-utilization/zone", "wms:report:list");
        m.put("GET /wms_inventory/reports/shortage", "wms:report:list");
        m.put("GET /wms_inventory/reports/shortage/export", "wms:report:list");
        m.put("GET /wms_inventory/reports/exception", "wms:report:list");
        m.put("GET /wms_inventory/reports/exception/export", "wms:report:list");
        m.put("GET /wms_inventory/reports/stocktake", "wms:report:list");
        m.put("GET /wms_inventory/reports/stocktake/export", "wms:report:list");
        m.put("GET /wms_dashboard/inventory", "wms:dashboard:list");
        m.put("GET /wms_dashboard/progress", "wms:dashboard:list");
        m.put("GET /wms_dashboard/inbound", "wms:dashboard:list");
        m.put("GET /wms_dashboard/outbound", "wms:dashboard:list");
        m.put("GET /wms_dashboard/exception-alert", "wms:dashboard:list");
        return m;
    }
}
