package com.wms_warehouse.adapter;

import java.util.List;
import java.util.Map;

/**
 * V5.5 对接方独立适配层契约：每个对接方一个实现类，负责字段映射、主数据校验与业务落点。
 * 三层幂等与 V3.3 映射/回传底座由 {@code V55CoreService} 统一提供，适配层不重写底座。
 */
public interface V55PartnerAdapter {

    /** 对应 V3.3 wms_open_app.app_code / wms_v55_partner.app_code */
    String appCode();

    String partnerName();

    /** 该适配器受理的 doc_type 列表（与 wms_v55_partner.doc_types 一致） */
    List<String> docTypes();

    /** 受理一条标准化业务载荷，返回统一结果（含 docNo/docId/status） */
    Map<String, Object> handle(String docType, Map<String, Object> body);
}
