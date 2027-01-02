package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V7.1 收货-上架闭环权限点（与 sys_menu 710501~710504 的 perms 同源）。
 *
 * <p>权限点缺失即 fail-closed（{@link PermissionChecker} 未注册映射的端点对非超管一律拒绝），
 * 因此本文件必须覆盖 {@code V71InboundController} 的全部端点。
 */
@Component
public class V71InboundApiPerms implements ApiPermContributor {

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        // F-01 元数据 + 收货容差配置
        m.put("GET /wms_receipt_record/v71/meta", "wms:v7.1:tolerance");
        m.put("POST /wms_receipt_record/v71/tolerance/page", "wms:v7.1:tolerance");
        m.put("GET /wms_receipt_record/v71/tolerance/detail", "wms:v7.1:tolerance");
        m.put("POST /wms_receipt_record/v71/tolerance", "wms:v7.1:tolerance");
        m.put("PUT /wms_receipt_record/v71/tolerance", "wms:v7.1:tolerance");
        m.put("POST /wms_receipt_record/v71/tolerance/status", "wms:v7.1:tolerance");
        m.put("DELETE /wms_receipt_record/v71/tolerance/{id}", "wms:v7.1:tolerance");
        // F-02 收货容差校验 + 只追加决策日志
        m.put("POST /wms_receipt_record/v71/tolerance/check", "wms:v7.1:tolerance");
        m.put("POST /wms_receipt_record/v71/tolerance/log/page", "wms:v7.1:tolerance");
        // F-03 收货差异登记与处理闭环
        m.put("POST /wms_receipt_record/v71/diff/register", "wms:v7.1:diff");
        m.put("POST /wms_receipt_record/v71/diff/page", "wms:v7.1:diff");
        m.put("POST /wms_receipt_record/v71/diff/handle", "wms:v7.1:diff");
        // F-04 上架执行与覆盖留痕
        m.put("POST /wms_putaway_task/v71/override/execute", "wms:v7.1:putaway");
        m.put("POST /wms_putaway_task/v71/override/page", "wms:v7.1:putaway");
        // F-05 汇总看板
        m.put("POST /wms_receipt_record/v71/stats/summary", "wms:v7.1:stats");
        return m;
    }
}
