package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V5.5 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 * 本类放 wms-inventory 模块（遵守「不改 wms-common」的版本隔离约束），
 * 由 PermissionChecker 通过 ApiPermContributor 自动扫描装配。
 *
 * integration=对接适配/统一单据/回传/退货出库之外的全部对接端点；
 * notify=通知模板与邮件/短信送达；returnout=退货出库（退供/退客户）。
 */
@Component
public class V55ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String integration = "wms:v5:integration";
        String notify = "wms:v5:notify";
        String returnout = "wms:v5:returnout";
        String base = "/wms_inventory/v55";

        // 公共与统一分发
        m.put("GET " + base + "/meta", integration);
        m.put("POST " + base + "/adapter/push", integration);
        m.put("POST " + base + "/doc/page", integration);
        m.put("GET " + base + "/doc/detail", integration);
        m.put("POST " + base + "/partner/page", integration);
        for (String act : new String[]{"pull", "ack", "replay", "page"}) {
            m.put("POST " + base + "/callback/" + act, integration);
        }

        // M15-1 ERP
        m.put("POST " + base + "/erp/purchase-in", integration);
        m.put("POST " + base + "/erp/purchase-in/receive", integration);
        m.put("POST " + base + "/erp/master/sync", integration);

        // M15-2 OMS
        m.put("POST " + base + "/oms/order", integration);
        m.put("POST " + base + "/oms/status", integration);

        // M15-3 TMS
        m.put("POST " + base + "/tms/shipment", integration);
        m.put("POST " + base + "/tms/waybill", integration);
        m.put("POST " + base + "/tms/trace", integration);
        m.put("POST " + base + "/tms/trace/page", integration);

        // M15-5 SRM
        m.put("POST " + base + "/srm/appointment", integration);
        m.put("POST " + base + "/srm/asn", integration);

        // M15-6 电商平台
        m.put("POST " + base + "/ecom/order", integration);
        m.put("POST " + base + "/ecom/shipping", integration);

        // M15-7 门店系统
        m.put("POST " + base + "/store/replenish", integration);
        m.put("POST " + base + "/store/transfer", integration);
        m.put("POST " + base + "/store/transfer/execute", integration);

        // M15-12 SOAP
        m.put("POST " + base + "/soap/invoke", integration);
        m.put("POST " + base + "/soap/log/page", integration);

        // M17-13 / M2-10 通知通道与模板
        for (String act : new String[]{"send", "delivery/page", "retry", "template/page", "template/save", "channel/push"}) {
            m.put("POST " + base + "/notify/" + act, notify);
        }

        // M4-4 退货出库
        for (String act : new String[]{"create", "approve", "execute", "cancel", "page"}) {
            m.put("POST " + base + "/returnout/" + act, returnout);
        }
        m.put("GET " + base + "/returnout/detail", returnout);
        return m;
    }
}
