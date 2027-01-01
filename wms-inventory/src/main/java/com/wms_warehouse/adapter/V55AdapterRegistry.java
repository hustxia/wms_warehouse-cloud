package com.wms_warehouse.adapter;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 按 appCode + docType 路由到对接方独立适配器（注册中心表：wms_v55_partner） */
@Component
public class V55AdapterRegistry {

    private final Map<String, V55PartnerAdapter> byApp = new HashMap<>();

    @Autowired
    public V55AdapterRegistry(List<V55PartnerAdapter> adapters) {
        for (V55PartnerAdapter a : adapters) {
            if (byApp.put(a.appCode(), a) != null) {
                throw new IllegalStateException("重复 V5.5 适配器 appCode：" + a.appCode());
            }
        }
    }

    public V55PartnerAdapter route(String appCode, String docType) {
        V55PartnerAdapter adapter = byApp.get(appCode);
        if (adapter == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "未注册对接方适配器：" + appCode);
        }
        if (docType != null && !adapter.docTypes().contains(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "适配器 " + adapter.partnerName() + " 不支持单据类型：" + docType);
        }
        return adapter;
    }

    /** 仅按 docType 路由（appCode 省略时，要求该 docType 唯一归属一个适配器） */
    public V55PartnerAdapter routeByDocType(String docType) {
        V55PartnerAdapter found = null;
        for (V55PartnerAdapter a : byApp.values()) {
            if (docType != null && a.docTypes().contains(docType)) {
                if (found != null) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "docType 归属多个适配器，请显式传 appCode：" + docType);
                }
                found = a;
            }
        }
        if (found == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "未找到支持该单据类型的适配器：" + docType);
        }
        return found;
    }

    public Map<String, Object> adapters() {
        Map<String, Object> out = new HashMap<>();
        byApp.forEach((code, a) -> out.put(code, Map.of(
                "name", a.partnerName(), "docTypes", a.docTypes())));
        return out;
    }
}
