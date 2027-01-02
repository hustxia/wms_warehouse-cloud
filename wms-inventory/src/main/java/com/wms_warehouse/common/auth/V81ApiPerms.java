package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V8.1 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 放在 wms-inventory 内、不修改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 *
 * <p>trace=元数据/节点定义/口径（公共读）；inbound=入库链路查询；outbound=出库链路查询。
 * 本版全只读，不注册任何写端点；召回导出复用既有 {@code wms:v4:trace}（/wms_inventory/v4/trace/recall-export），
 * 不在本类重复注册，避免出现第二套导出权限点。
 */
@Component
public class V81ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String trace = "wms:v8.1:trace";
        String inbound = "wms:v8.1:inbound";
        String outbound = "wms:v8.1:outbound";
        String base = "/wms_inventory/v81";

        m.put("GET " + base + "/meta", trace);
        m.put("POST " + base + "/trace/inbound", inbound);
        m.put("POST " + base + "/trace/outbound", outbound);
        return m;
    }
}
