package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V8.2 盘点差异审核闭环 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 放在 wms-inventory 内、不改 wms-common；PermissionChecker 通过 ApiPermContributor bean 自动收集。
 *
 * <p>diff=差异行（生成/打原因码/提交/审核/调整/解冻/轨迹）；reason=原因码字典配置。
 * 原因码配置页与差异审核页都需要 meta（只读枚举与字典），meta 归 diff，
 * 因此菜单授权时两个页面权限点要一起给（见设计文档 §7）。
 */
@Component
public class V82ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String diff = "wms:v8.2:diff";
        String reason = "wms:v8.2:reason";
        String base = "/wms_inventory/v82/stocktake";

        m.put("GET " + base + "/meta", diff);
        m.put("GET " + base + "/diff/flow", diff);

        for (String p : new String[]{"/diff/page", "/diff/sync", "/diff/reason", "/diff/submit",
                "/diff/approve", "/diff/reject", "/diff/adjust"}) {
            m.put("POST " + base + p, diff);
        }
        // 解冻：路径带盘点单 ID，PermissionChecker 支持 {id} 段通配
        m.put("POST " + base + "/{id}/unfreeze", diff);

        for (String p : new String[]{"/reason/page", "/reason/save", "/reason/toggle"}) {
            m.put("POST " + base + p, reason);
        }
        return m;
    }
}
