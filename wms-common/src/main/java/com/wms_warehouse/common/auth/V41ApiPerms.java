package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V4.1 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * transfer=调拨单读写与全部动作；transit=在途查询；diff=差异查询与处理。
 */
@Component
public class V41ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String transfer = "wms:v4:transfer";
        String transit = "wms:v4:transit";
        String diff = "wms:v4:diff";

        m.put("POST /wms_inventory/v41/transfer/create", transfer);
        m.put("POST /wms_inventory/v41/transfer/approve", transfer);
        m.put("POST /wms_inventory/v41/transfer/cancel", transfer);
        m.put("POST /wms_inventory/v41/transfer/out", transfer);
        m.put("POST /wms_inventory/v41/transfer/receive", transfer);
        m.put("POST /wms_inventory/v41/transfer/shortage", transfer);
        m.put("POST /wms_inventory/v41/transfer/page", transfer);
        m.put("GET /wms_inventory/v41/transfer/{id}", transfer);
        m.put("GET /wms_inventory/v41/meta", transfer);

        m.put("POST /wms_inventory/v41/transit/page", transit);
        m.put("GET /wms_inventory/v41/transit/summary", transit);

        m.put("POST /wms_inventory/v41/diff/page", diff);
        m.put("POST /wms_inventory/v41/transfer/resolve", diff);
        return m;
    }
}
