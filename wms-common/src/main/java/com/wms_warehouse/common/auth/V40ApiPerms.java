package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** V4.0 端点-权限点映射（fail-closed：未注册读写都拒绝）。 */
@Component
public class V40ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String dash = "wms:v4:dashboard";
        String trace = "wms:v4:trace";
        String bill = "wms:v4:billing";
        String advice = "wms:v4:advice";
        String qc = "wms:v4:qc";
        String outbox = "wms:v4:outbox";
        String owner = "wms:v4:owner";

        m.put("POST /wms_inventory/v4/owner-scope/page", dash);
        m.put("GET /wms_inventory/v4/dashboard/owner", dash);
        m.put("POST /wms_inventory/v4/audit/page", owner);

        m.put("POST /wms_inventory/v4/outbox/enqueue", outbox);
        m.put("POST /wms_inventory/v4/outbox/page", outbox);
        m.put("POST /wms_inventory/v4/outbox/compensate", outbox);
        m.put("POST /wms_inventory/v4/dead-letter/page", outbox);
        m.put("POST /wms_inventory/v4/dead-letter/{id}/replay", outbox);

        m.put("POST /wms_inventory/v4/trace/forward", trace);
        m.put("POST /wms_inventory/v4/trace/backward", trace);
        m.put("GET /wms_inventory/v4/trace/recall-export", trace);
        m.put("POST /wms_inventory/v4/sn/register", trace);
        m.put("POST /wms_inventory/v4/sn/page", trace);
        m.put("GET /wms_inventory/v4/sn/{snCode}", trace);

        m.put("POST /wms_inventory/v4/billing/generate", bill);
        m.put("POST /wms_inventory/v4/billing/page", bill);
        m.put("POST /wms_inventory/v4/billing/{id}/confirm", bill);
        m.put("POST /wms_inventory/v4/billing/{id}/void", bill);
        m.put("GET /wms_inventory/v4/billing/{id}/export", bill);

        m.put("POST /wms_inventory/v4/advice/generate", advice);
        m.put("POST /wms_inventory/v4/advice/page", advice);
        m.put("POST /wms_inventory/v4/advice/{id}/confirm", advice);

        m.put("POST /wms_inventory/v4/qc/hold", qc);
        m.put("POST /wms_inventory/v4/qc/approve/{id}", qc);
        m.put("POST /wms_inventory/v4/qc/expiry-lock", qc);
        m.put("POST /wms_inventory/v4/qc/page", qc);

        m.put("POST /pda/v4/offline/sync", "wms_warehouse_pda:operation");
        return m;
    }
}
