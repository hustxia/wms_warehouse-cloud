package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V7.1 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 放在 wms-inventory 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 * health=库存健康度评分/快照/趋势；replenish=补货建议生成与确认闭环；board=健康看板与只读 CSV 导出。
 */
@Component
public class V71ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String health = "wms:v7.1:health";
        String replenish = "wms:v7.1:replenish";
        String board = "wms:v7.1:board";
        String base = "/wms_inventory/v71";

        m.put("GET " + base + "/meta", health);

        for (String p : new String[]{"/health/calc", "/health/snapshot/recalc",
                "/health/snapshot/page", "/health/trend"}) {
            m.put("POST " + base + p, health);
        }

        for (String p : new String[]{"/advice/generate", "/advice/page", "/advice/confirm",
                "/advice/reject"}) {
            m.put("POST " + base + p, replenish);
        }

        for (String p : new String[]{"/board/dashboard", "/export/csv"}) {
            m.put("POST " + base + p, board);
        }
        return m;
    }
}
