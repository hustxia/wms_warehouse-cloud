package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V7.1 出库域端点-权限点映射（fail-closed：未注册读写都拒绝）。
 *
 * <p>放在 wms-outbound 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 * sla=承诺时效/口径配置/判定扫描；repick=短拣补拣闭环与缺货关闭；board=履约看板。
 * 对应 sys_menu 721101~721103，授 role 2/3/4。
 */
@Component
public class V71OutboundApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String sla = "wms:v7.1:sla";
        String repick = "wms:v7.1:repick";
        String board = "wms:v7.1:board";
        String base = "/wms_outbound_order/v71";

        m.put("GET " + base + "/meta", sla);
        m.put("GET " + base + "/sla/detail", sla);
        for (String p : new String[]{"/policy/page", "/policy/save", "/sla/create", "/sla/page",
                "/sla/scan", "/sla/breach/page"}) {
            m.put("POST " + base + p, sla);
        }

        m.put("GET " + base + "/repick/detail", repick);
        for (String p : new String[]{"/repick/confirm", "/repick/assign", "/repick/done", "/repick/cancel",
                "/repick/page", "/repick/stockout-close", "/stockout/page"}) {
            m.put("POST " + base + p, repick);
        }

        m.put("POST " + base + "/board", board);
        return m;
    }
}
