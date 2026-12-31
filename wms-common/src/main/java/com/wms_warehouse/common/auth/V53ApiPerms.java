package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V5.3 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * ops=作业补缺与审批（/wms_inventory/v53/** 作业族、/wms_outbound_order/v53/**、/wms_wave/v53/**）；
 * audit=治理（审计/差错率/升级规则/仓库授权）；pda=移动端（盲收/退货/补货）。
 */
@Component
public class V53ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String ops = "wms:v5:ops";
        String audit = "wms:v5:audit";
        String pda = "wms:v5:pda";

        // ---------- wms-inventory：审批与库内作业 ----------
        m.put("GET /wms_inventory/v53/meta", ops);

        m.put("POST /wms_inventory/v53/transfer-apply/create", ops);
        m.put("POST /wms_inventory/v53/transfer-apply/submit", ops);
        m.put("POST /wms_inventory/v53/transfer-apply/cancel", ops);
        m.put("POST /wms_inventory/v53/transfer-apply/approve", ops);
        m.put("POST /wms_inventory/v53/transfer-apply/page", ops);
        m.put("GET /wms_inventory/v53/transfer-apply/{id}", ops);

        m.put("POST /wms_inventory/v53/owner-transfer/create", ops);
        m.put("POST /wms_inventory/v53/owner-transfer/page", ops);

        for (String act : new String[]{"create", "execute", "cancel", "page"}) {
            m.put("POST /wms_inventory/v53/replenish/" + act, ops);
            m.put("POST /wms_inventory/v53/off-shelf/" + act, ops);
        }

        m.put("POST /wms_inventory/v53/loc-clean/suggest", ops);
        m.put("POST /wms_inventory/v53/loc-clean/confirm", ops);
        m.put("POST /wms_inventory/v53/loc-clean/cancel", ops);
        m.put("POST /wms_inventory/v53/loc-clean/page", ops);
        m.put("GET /wms_inventory/v53/loc-clean/{id}", ops);

        m.put("POST /wms_inventory/v53/pick/merge-candidates", ops);
        m.put("POST /wms_inventory/v53/pick/merge", ops);
        m.put("POST /wms_inventory/v53/pick/merge/finish", ops);
        m.put("POST /wms_inventory/v53/pick/merge/cancel", ops);
        m.put("POST /wms_inventory/v53/pick/merge/page", ops);

        // ---------- wms-inventory：移动端 ----------
        m.put("GET /wms_inventory/v53/pda/blind-receive/{inboundOrderNo}", pda);
        m.put("POST /wms_inventory/v53/pda/blind-receive/submit", pda);
        m.put("POST /wms_inventory/v53/pda/blind-receive/page", audit);
        m.put("GET /wms_inventory/v53/pda/return/scan", pda);
        m.put("POST /wms_inventory/v53/pda/return/receive", pda);
        m.put("POST /wms_inventory/v53/pda/return/putaway", pda);
        m.put("GET /wms_inventory/v53/pda/replenish/tasks", pda);
        m.put("POST /wms_inventory/v53/pda/replenish/scan", pda);
        m.put("POST /wms_inventory/v53/pda/replenish/confirm", pda);

        // ---------- wms-inventory：治理 ----------
        m.put("POST /wms_inventory/v53/escalation/rule/save", audit);
        m.put("POST /wms_inventory/v53/escalation/rule/page", audit);
        m.put("POST /wms_inventory/v53/escalation/run", audit);
        m.put("POST /wms_inventory/v53/audit/page", audit);
        m.put("GET /wms_inventory/v53/report/error-rate", audit);
        m.put("POST /wms_inventory/v53/wh-auth/list", audit);
        m.put("POST /wms_inventory/v53/wh-auth/save", audit);
        m.put("POST /wms_inventory/v53/wh-auth/revoke", audit);

        // ---------- wms-outbound：出库审核与波次模板 ----------
        m.put("POST /wms_outbound_order/v53/submit-audit", ops);
        m.put("POST /wms_outbound_order/v53/audit", ops);
        m.put("POST /wms_outbound_order/v53/page", ops);

        m.put("POST /wms_wave/v53/template/save", ops);
        m.put("POST /wms_wave/v53/template/page", ops);
        m.put("POST /wms_wave/v53/template/delete", ops);
        m.put("POST /wms_wave/v53/generate", ops);
        return m;
    }
}
