package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V6.1 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 *
 * <p>放在 wms-inventory 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 * run=对账任务与快照；diff=差异工单/原因/统计/导出；adjust=双人复核与冲销闭环。
 * 对应 sys_menu 611101~611103，授 role 2/3/4。
 */
@Component
public class V61ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String run = "wms:v6.1:run";
        String diff = "wms:v6.1:diff";
        String adjust = "wms:v6.1:adjust";
        String base = "/wms_inventory/v61";

        m.put("GET " + base + "/meta", run);
        for (String p : new String[]{"/snapshot/capture", "/snapshot/page", "/run/scan", "/run/page"}) {
            m.put("POST " + base + p, run);
        }
        for (String p : new String[]{"/run/detail"}) {
            m.put("GET " + base + p, run);
        }

        for (String p : new String[]{"/diff/page", "/diff/transition", "/diff/reason",
                "/stats/trend", "/stats/summary", "/export/diff-csv"}) {
            m.put("POST " + base + p, diff);
        }
        m.put("GET " + base + "/diff/detail", diff);

        for (String p : new String[]{"/review/submit", "/review/confirm", "/review/page",
                "/adjust/execute", "/adjust/page", "/diff/close"}) {
            m.put("POST " + base + p, adjust);
        }
        m.put("GET " + base + "/adjust/detail", adjust);
        return m;
    }
}
