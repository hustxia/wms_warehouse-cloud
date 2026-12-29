package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V3.3 F-04：主数据导入端点权限点（与 sys_menu wms:import:* 同源）。 */
@Component
public class V33MasterImportApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("GET /wms_master_import/template", "wms:import:list");
        m.put("POST /wms_master_import/preview", "wms:import:add");
        m.put("POST /wms_master_import/commit", "wms:import:add");
        m.put("POST /wms_master_import/page", "wms:import:list");
        m.put("GET /wms_master_import/{batchNo}", "wms:import:list");
        return m;
    }
}
