package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V6.2 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 放在 wms-inventory 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 * trace=链路/慢SQL/健康/只读导出；dlq=死信与运维处置；alert=告警/静默/看板（对应 sys_menu 621101~621103）。
 */
@Component
public class V62ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String trace = "wms:v6:trace";
        String dlq = "wms:v6:dlq";
        String alert = "wms:v6:alert";
        String base = "/wms_inventory/v62";

        m.put("GET " + base + "/meta", trace);

        for (String p : new String[]{"/trace/span/save", "/trace/span/page", "/slow-sql/threshold/save",
                "/slow-sql/record", "/slow-sql/page", "/slow-sql/top", "/export/csv"}) {
            m.put("POST " + base + p, trace);
        }
        for (String p : new String[]{"/trace/tree", "/trace/span/detail", "/slow-sql/threshold"}) {
            m.put("GET " + base + p, trace);
        }

        for (String p : new String[]{"/dlq/page", "/dlq/replay", "/dlq/replay/page"}) {
            m.put("POST " + base + p, dlq);
        }
        m.put("GET " + base + "/dlq/replay/detail", dlq);

        for (String p : new String[]{"/ticket/create", "/ticket/page", "/ticket/log", "/ticket/log/page"}) {
            m.put("POST " + base + p, dlq);
        }

        for (String p : new String[]{"/alert/page", "/alert/action"}) {
            m.put("POST " + base + p, alert);
        }
        m.put("GET " + base + "/alert/detail", alert);

        for (String p : new String[]{"/silence/create", "/silence/revoke", "/silence/page", "/silence/effective"}) {
            m.put("POST " + base + p, alert);
        }
        for (String p : new String[]{"/health/snapshot", "/dashboard/overview"}) {
            m.put("POST " + base + p, alert);
        }
        return m;
    }
}
