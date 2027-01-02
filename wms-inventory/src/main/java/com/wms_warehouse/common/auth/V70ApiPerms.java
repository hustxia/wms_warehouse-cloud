package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V7.0 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 放在 wms-inventory 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 * analytics=统一指标与看板/导出；subscription=报表订阅与导出任务；openapi=密钥轮换/限流/SLA/应用治理。
 */
@Component
public class V70ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String analytics = "wms:v7:analytics";
        String subscription = "wms:v7:subscription";
        String openapi = "wms:v7:openapi";
        String base = "/wms_inventory/v70";

        m.put("GET " + base + "/meta", analytics);
        m.put("GET " + base + "/export/csv", analytics);
        for (String p : new String[]{
                "/metric/dict", "/snapshot/generate", "/snapshot/page", "/dashboard", "/guard/verify"}) {
            m.put("POST " + base + p, analytics);
        }

        for (String p : new String[]{"/subscription/page", "/subscription/save",
                "/subscription/run", "/subscription/toggle"}) {
            m.put("POST " + base + p, subscription);
        }

        for (String p : new String[]{"/open/key/rotate", "/open/key/history",
                "/open/rate/page", "/open/rate/save", "/open/rate/toggle", "/open/rate/effective",
                "/open/sla/page", "/open/sla/calc", "/open/app/health", "/open/app/toggle"}) {
            m.put("POST " + base + p, openapi);
        }
        return m;
    }
}
