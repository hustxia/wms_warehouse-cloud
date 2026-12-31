package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V5.4 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * vas=增值工单/生产与 MES（/wms_inventory/v54/vas/**、produce/**、mes/**）；
 * crossdock=越库与直通；consignment=寄售与 VMI。
 */
@Component
public class V54ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String vas = "wms:v5:vas";
        String crossdock = "wms:v5:crossdock";
        String consignment = "wms:v5:consignment";
        String base = "/wms_inventory/v54";

        m.put("GET " + base + "/meta", vas);

        for (String act : new String[]{"create", "start", "finish", "cancel", "page"}) {
            m.put("POST " + base + "/vas/" + act, vas);
        }
        m.put("GET " + base + "/vas/detail", vas);
        m.put("POST " + base + "/vas/charge/page", vas);

        for (String act : new String[]{"create", "confirm", "cancel", "page"}) {
            m.put("POST " + base + "/crossdock/" + act, crossdock);
        }

        for (String act : new String[]{"in", "out", "page", "stock"}) {
            m.put("POST " + base + "/consignment/" + act, consignment);
        }

        for (String act : new String[]{"receipt", "issue", "page"}) {
            m.put("POST " + base + "/produce/" + act, vas);
        }
        m.put("POST " + base + "/mes/material", vas);
        m.put("POST " + base + "/mes/log/page", vas);
        return m;
    }
}
