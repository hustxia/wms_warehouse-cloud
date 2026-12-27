package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.2 异常单 / 库存调整单权限点（与 sys_menu.perms wms:exception:* / wms:adjust:* 同源） */
@Component
public class V32OpsApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /wms_exception_order/page", "wms:exception:list");
        m.put("POST /wms_exception_order", "wms:exception:add");
        m.put("POST /wms_exception_order/{id}/{action}", "wms:exception:edit");
        m.put("POST /wms_inventory_adjust/page", "wms:adjust:list");
        m.put("POST /wms_inventory_adjust", "wms:adjust:add");
        m.put("POST /wms_inventory_adjust/{id}/{action}", "wms:adjust:edit");
        m.put("POST /wms_alert_rule/page", "wms:alert:list");
        m.put("POST /wms_alert_rule", "wms:alert:add");
        m.put("PUT /wms_alert_rule", "wms:alert:edit");
        m.put("DELETE /wms_alert_rule/{id}", "wms:alert:remove");
        m.put("POST /wms_alert/scan", "wms:alert:edit");
        m.put("POST /wms_alert_event/page", "wms:alert:list");
        m.put("POST /wms_alert_event/{id}/{action}", "wms:alert:edit");
        m.put("POST /wms_stocktake_plan/page", "wms:stocktakePlan:list");
        m.put("POST /wms_stocktake_plan", "wms:stocktakePlan:add");
        m.put("PUT /wms_stocktake_plan", "wms:stocktakePlan:edit");
        m.put("DELETE /wms_stocktake_plan/{id}", "wms:stocktakePlan:remove");
        m.put("POST /wms_stocktake_plan/{id}/generate", "wms:stocktakePlan:edit");
        m.put("GET /wms_stocktake_plan/{id}/report", "wms:stocktakePlan:list");
        return m;
    }
}
