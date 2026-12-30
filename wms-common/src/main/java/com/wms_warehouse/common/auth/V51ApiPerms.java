package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V5.1 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * rma=退货预约与原因码 / receipt=退货收货、质检与上架 / disposal=报废换货处置、追溯与报表。
 */
@Component
public class V51ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String rma = "wms:v5:rma";
        String receipt = "wms:v5:receipt";
        String disposal = "wms:v5:disposal";

        m.put("GET /wms_inventory/v51/meta", rma);

        m.put("POST /wms_inventory/v51/request/create", rma);
        m.put("POST /wms_inventory/v51/request/approve", rma);
        m.put("POST /wms_inventory/v51/request/reject", rma);
        m.put("POST /wms_inventory/v51/request/cancel", rma);
        m.put("POST /wms_inventory/v51/request/page", rma);
        m.put("GET /wms_inventory/v51/request/{id}", rma);

        m.put("POST /wms_inventory/v51/receipt/create", receipt);
        m.put("POST /wms_inventory/v51/receipt/qc", receipt);
        m.put("POST /wms_inventory/v51/receipt/putaway", receipt);
        m.put("POST /wms_inventory/v51/receipt/page", receipt);
        m.put("GET /wms_inventory/v51/receipt/{id}", receipt);

        m.put("POST /wms_inventory/v51/disposal/create", disposal);
        m.put("POST /wms_inventory/v51/disposal/page", disposal);
        m.put("GET /wms_inventory/v51/trace", disposal);
        m.put("POST /wms_inventory/v51/report/reason", disposal);
        return m;
    }
}
