package com.wms_warehouse.pda.config;

import com.wms_warehouse.common.auth.ApiPermContributor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V3.1 PDA 端点-权限映射（V2.0 F-08 fail-closed：未注册端点读写都拒绝）。
 */
@Component
public class PdaApiPerms implements ApiPermContributor {

    private static final String LIST = "wms_warehouse_pda:list";
    private static final String OP = "wms_warehouse_pda:operation";

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        m.put("POST /pda/barcode/rules/page", LIST);
        m.put("POST /pda/barcode/rules", OP);
        m.put("PUT /pda/barcode/rules", OP);
        m.put("DELETE /pda/barcode/rules/{id}", OP);
        m.put("POST /pda/barcode/generate", OP);
        m.put("POST /pda/barcode/parse", LIST);
        m.put("POST /pda/label/templates/page", LIST);
        m.put("POST /pda/label/templates", OP);
        m.put("PUT /pda/label/templates", OP);
        m.put("DELETE /pda/label/templates/{id}", OP);
        m.put("POST /pda/label/render", LIST);
        m.put("POST /pda/tasks/pool", LIST);
        m.put("POST /pda/tasks/sync", OP);
        m.put("POST /pda/tasks/assign", OP);
        m.put("POST /pda/tasks/claim", OP);
        m.put("POST /pda/tasks/release", OP);
        m.put("POST /pda/tasks/progress", LIST);
        m.put("POST /pda/scan/verify", LIST);
        m.put("POST /pda/receive", OP);
        m.put("POST /pda/putaway", OP);
        m.put("POST /pda/pick", OP);
        m.put("POST /pda/check", OP);
        m.put("POST /pda/ship", OP);
        // V3.2 F-06/F-10/F-11/F-12
        m.put("POST /pda/tasks/board", "wms:taskPool:list");
        m.put("POST /pda/tasks/reassign", "wms:taskPool:edit");
        m.put("POST /pda/tasks/reclaim", "wms:taskPool:edit");
        m.put("POST /pda/tasks/performance", "wms:taskPool:list");
        m.put("POST /pda/stocktake/scan", "wms:stocktakePlan:edit");
        m.put("GET /pda/reports/performance", "wms:report:list");
        m.put("GET /pda/reports/performance/export", "wms:report:list");
        m.put("GET /pda/reports/pick-efficiency", "wms:report:list");
        m.put("GET /pda/reports/pick-efficiency/export", "wms:report:list");
        m.put("GET /pda/dashboard/tasks", "wms:dashboard:list");
        m.put("GET /pda/dashboard/exception-alert", "wms:dashboard:list");
        return m;
    }
}
