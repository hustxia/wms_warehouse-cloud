package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V6.0 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 放在 wms-inventory 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 * strategy=策略配置与业务决策；decision=决策留痕；billing=阶梯计费。
 */
@Component
public class V60ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String strategy = "wms:v6:strategy";
        String decision = "wms:v6:decision";
        String billing = "wms:v6:billing";
        String base = "/wms_inventory/v60";

        m.put("GET " + base + "/meta", strategy);

        for (String p : new String[]{
                "/strategy/page", "/strategy/save", "/strategy/toggle", "/strategy/switch",
                "/strategy/candidates", "/strategy/allocate",
                "/pick/advise", "/pick/path/override",
                "/wave/plan", "/order/split", "/order/split/page",
                "/carrier/select", "/location/assign", "/replenish/plan",
                "/order/merge/plan", "/priority/plan"}) {
            m.put("POST " + base + p, strategy);
        }
        m.put("GET " + base + "/strategy/effective", strategy);

        m.put("POST " + base + "/decision/page", decision);
        m.put("GET " + base + "/decision/detail", decision);

        for (String p : new String[]{"/billing/tier/page", "/billing/tier/save", "/billing/tier/calc"}) {
            m.put("POST " + base + p, billing);
        }
        return m;
    }
}
