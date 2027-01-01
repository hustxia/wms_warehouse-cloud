package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V5.6 端点-权限点映射（fail-closed：未注册读写都拒绝）。
 *
 * <p>放在 wms-inventory 模块内（不修改共享 wms-common），由 WmsInventoryApplication 组件扫描加载；
 * 所有 50 个 V5.6 端点均在本服务，网关 /wms_inventory/** 路由直达本服务权限校验。
 * device=设备档案/利用率；hardware=语音/PTL/RFID/称重/播种；industry=2D 库位/大屏/冷链/危化/归档/报表。
 */
@Component
public class V56ApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        String device = "wms:v5:device";
        String hardware = "wms:v5:hardware";
        String industry = "wms:v5:industry";
        String base = "/wms_inventory/v56";

        m.put("GET " + base + "/meta", device);

        // 设备档案与利用率
        for (String act : new String[]{"create", "status", "page"}) {
            m.put("POST " + base + "/device/" + act, device);
        }
        m.put("GET " + base + "/device/detail", device);
        m.put("POST " + base + "/device/printers", device);
        m.put("POST " + base + "/usage/log", device);
        m.put("POST " + base + "/usage/utilization", device);

        // 语音拣货
        for (String act : new String[]{"create", "confirm", "complete", "cancel", "page"}) {
            m.put("POST " + base + "/voice/" + act, hardware);
        }
        m.put("GET " + base + "/voice/detail", hardware);

        // 电子标签 PTL
        for (String act : new String[]{"tag/create", "tag/page", "light", "confirm", "off", "signal/page"}) {
            m.put("POST " + base + "/ptl/" + act, hardware);
        }

        // RFID 与称重
        m.put("POST " + base + "/rfid/read", hardware);
        m.put("POST " + base + "/rfid/write", hardware);
        m.put("POST " + base + "/rfid/page", hardware);
        m.put("POST " + base + "/scale/read", hardware);
        m.put("POST " + base + "/scale/page", hardware);

        // 分拣播种
        for (String act : new String[]{"wall/create", "task/create", "slot/confirm", "complete", "cancel", "page"}) {
            m.put("POST " + base + "/sort/" + act, hardware);
        }
        m.put("GET " + base + "/sort/detail", hardware);

        // 2D 库位与大屏
        m.put("POST " + base + "/location/map", industry);
        m.put("GET " + base + "/screen/status", industry);

        // 冷链温控
        m.put("POST " + base + "/temp/threshold/upsert", industry);
        m.put("POST " + base + "/temp/sample", industry);
        m.put("POST " + base + "/temp/sample/page", industry);

        // 危险品与特殊物料
        m.put("POST " + base + "/hazmat/material/upsert", industry);
        m.put("POST " + base + "/hazmat/rule/upsert", industry);
        m.put("POST " + base + "/hazmat/check", industry);
        m.put("POST " + base + "/hazmat/page", industry);
        m.put("POST " + base + "/hazmat/rule/page", industry);

        // 数据归档
        for (String act : new String[]{"create", "sample/add", "page", "sample/page"}) {
            m.put("POST " + base + "/archive/" + act, industry);
        }

        // 自定义报表目录
        for (String act : new String[]{"upsert", "export", "page", "export/page"}) {
            m.put("POST " + base + "/report/" + act, industry);
        }
        return m;
    }
}
