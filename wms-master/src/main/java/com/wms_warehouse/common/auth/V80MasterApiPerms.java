package com.wms_warehouse.common.auth;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * V8.0 维度收口权限点（与 sys_menu 840801~840803 的 perms 同源）。
 *
 * <p>权限点缺失即 fail-closed（{@link PermissionChecker} 未注册映射的端点对非超管一律拒绝），
 * 因此本文件必须覆盖 {@code V80MasterController} 的全部端点。
 * {@code /internal/org/scope} 走内部令牌鉴权，不经网关，不在此登记。
 */
@Component
public class V80MasterApiPerms implements ApiPermContributor {

    /** 组织主数据（含单据组织归属） */
    public static final String ORG = "wms:v8:org";

    /** 包装单位换算 */
    public static final String PACK = "wms:v8:pack";

    /** 序列号规则与生成 */
    public static final String SN = "wms:v8:sn";

    @Override
    public Map<String, String> endpointPerms() {
        Map<String, String> m = new HashMap<>();
        // 元数据 + 组织范围
        m.put("GET /wms_master/v80/meta", ORG);
        m.put("GET /wms_master/v80/org/scope", ORG);
        // M2-12 组织主数据
        m.put("POST /wms_master/v80/org/page", ORG);
        m.put("POST /wms_master/v80/org/save", ORG);
        m.put("POST /wms_master/v80/org/delete", ORG);
        m.put("POST /wms_master/v80/org/default", ORG);
        m.put("POST /wms_master/v80/org/doc/page", ORG);
        m.put("POST /wms_master/v80/org/doc/bind", ORG);
        // M1-11 包装单位换算
        m.put("POST /wms_master/v80/pack-conv/page", PACK);
        m.put("POST /wms_master/v80/pack-conv/save", PACK);
        m.put("POST /wms_master/v80/pack-conv/delete", PACK);
        m.put("POST /wms_master/v80/pack-conv/resolve", PACK);
        // M1-13 序列号规则与生成
        m.put("POST /wms_master/v80/sn-rule/page", SN);
        m.put("POST /wms_master/v80/sn-rule/save", SN);
        m.put("POST /wms_master/v80/sn-rule/delete", SN);
        m.put("POST /wms_master/v80/sn/generate", SN);
        return m;
    }
}
