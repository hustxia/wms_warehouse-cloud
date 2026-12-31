package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V5.2 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * qc=质检作业与质检基础配置（/wms_inventory/v52/**）/ md=主数据基座与库位温区（/wms_master/v52/**）。
 */
@Component
public class V52ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String qc = "wms:v5:qc";
        String md = "wms:v5:md";

        // ---------- 质检族 ----------
        m.put("GET /wms_inventory/v52/meta", qc);

        m.put("POST /wms_inventory/v52/qc/create", qc);
        m.put("POST /wms_inventory/v52/qc/sample", qc);
        m.put("POST /wms_inventory/v52/qc/judge", qc);
        m.put("POST /wms_inventory/v52/qc/close", qc);
        m.put("POST /wms_inventory/v52/qc/outbound-release", qc);
        m.put("POST /wms_inventory/v52/qc/concession/apply", qc);
        m.put("POST /wms_inventory/v52/qc/concession/approve", qc);
        m.put("POST /wms_inventory/v52/qc/page", qc);
        m.put("GET /wms_inventory/v52/qc/report", qc);
        m.put("GET /wms_inventory/v52/qc/trace", qc);
        m.put("GET /wms_inventory/v52/qc/{id}", qc);

        m.put("POST /wms_inventory/v52/sampling-rule/page", qc);
        m.put("POST /wms_inventory/v52/sampling-rule/save", qc);
        m.put("POST /wms_inventory/v52/sampling-rule/delete", qc);

        m.put("POST /wms_inventory/v52/inspect-item/page", qc);
        m.put("POST /wms_inventory/v52/inspect-item/save", qc);
        m.put("POST /wms_inventory/v52/inspect-item/delete", qc);

        m.put("POST /wms_inventory/v52/exemption/page", qc);
        m.put("POST /wms_inventory/v52/exemption/save", qc);
        m.put("POST /wms_inventory/v52/exemption/delete", qc);

        // ---------- 主数据族 ----------
        m.put("GET /wms_master/v52/meta", md);
        for (String res : new String[]{"supplier", "customer", "carrier", "pack-unit", "team", "staff"}) {
            m.put("POST /wms_master/v52/" + res + "/page", md);
            m.put("POST /wms_master/v52/" + res + "/save", md);
            m.put("POST /wms_master/v52/" + res + "/delete", md);
        }
        m.put("POST /wms_master/v52/location/page", md);
        m.put("POST /wms_master/v52/location/save", md);
        m.put("POST /wms_master/v52/temp-check", md);
        return m;
    }
}
