package com.wms_warehouse.pda.config;

import com.wms_warehouse.common.auth.ApiPermContributor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.3 F-03：打印机档案与打印任务端点权限点（与 sys_menu wms:print:* 同源）。 */
@Component
public class V33PrintApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /wms_printer/page", "wms:print:list");
        m.put("GET /wms_printer/options", "wms:print:list");
        m.put("GET /wms_printer/{id}", "wms:print:list");
        m.put("POST /wms_printer", "wms:print:add");
        m.put("PUT /wms_printer", "wms:print:edit");
        m.put("DELETE /wms_printer/{id}", "wms:print:remove");
        m.put("POST /wms_printer/{id}/default", "wms:print:edit");
        m.put("POST /wms_print_job/render", "wms:print:add");
        m.put("POST /wms_print_job/page", "wms:print:list");
        m.put("GET /wms_print_job/{id}", "wms:print:list");
        m.put("GET /wms_print_job/export", "wms:print:list");
        m.put("POST /wms_print_job/{id}/printed", "wms:print:edit");
        m.put("POST /wms_print_job/{id}/failed", "wms:print:edit");
        return m;
    }
}
