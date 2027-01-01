package com.wms_warehouse.controller;

import com.wms_warehouse.adapter.V55AdapterRegistry;
import com.wms_warehouse.adapter.V55EcomAdapter;
import com.wms_warehouse.adapter.V55ErpAdapter;
import com.wms_warehouse.adapter.V55NotifyAdapter;
import com.wms_warehouse.adapter.V55OmsAdapter;
import com.wms_warehouse.adapter.V55PartnerAdapter;
import com.wms_warehouse.adapter.V55ReturnOutAdapter;
import com.wms_warehouse.adapter.V55SoapAdapter;
import com.wms_warehouse.adapter.V55SrmAdapter;
import com.wms_warehouse.adapter.V55StoreAdapter;
import com.wms_warehouse.adapter.V55TmsAdapter;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.V55CoreService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V5.5 对外集成与通知通道统一入口（网关 /wms_inventory/** → wms-inventory）。
 * 权限点见 {@code V55ApiPerms}：integration / notify / returnout。
 * 所有写端点 requestId 必填；响应统一 {code,msg,data}。
 */
@RestController
public class V55Controller {

    @Autowired private V55CoreService core;
    @Autowired private V55AdapterRegistry registry;
    @Autowired private V55ErpAdapter erp;
    @Autowired private V55OmsAdapter oms;
    @Autowired private V55TmsAdapter tms;
    @Autowired private V55SrmAdapter srm;
    @Autowired private V55EcomAdapter ecom;
    @Autowired private V55StoreAdapter store;
    @Autowired private V55SoapAdapter soap;
    @Autowired private V55NotifyAdapter notify;
    @Autowired private V55ReturnOutAdapter returnOut;

    private static Map<String, Object> body(Map<String, Object> b) {
        return b == null ? Map.of() : b;
    }

    private Map<String, Object> dispatch(String appCode, String docType, Map<String, Object> b) {
        V55PartnerAdapter adapter = registry.route(appCode, docType);
        return adapter.handle(docType, body(b));
    }

    // ---------------- 公共与统一分发 ----------------

    @GetMapping("/wms_inventory/v55/meta")
    public Result<Map<String, Object>> meta() {
        return Result.ok(core.meta());
    }

    /** 统一适配分发入口：{requestId, appCode, docType, extOrderNo, ...} */
    @PostMapping("/wms_inventory/v55/adapter/push")
    public Result<Map<String, Object>> adapterPush(@RequestBody(required = false) Map<String, Object> b) {
        Map<String, Object> body = body(b);
        String appCode = V55CoreService.str(body, "appCode");
        String docType = V55CoreService.str(body, "docType");
        if (appCode == null) {
            V55PartnerAdapter adapter = registry.routeByDocType(docType);
            return Result.ok(adapter.handle(docType, body));
        }
        return Result.ok(dispatch(appCode, docType, body));
    }

    @PostMapping("/wms_inventory/v55/doc/page")
    public Result<Map<String, Object>> docPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.docPage(body(b)));
    }

    @GetMapping("/wms_inventory/v55/doc/detail")
    public Result<Map<String, Object>> docDetail(@RequestParam("docNo") String docNo) {
        return Result.ok(core.docDetail(docNo));
    }

    @PostMapping("/wms_inventory/v55/partner/page")
    public Result<Map<String, Object>> partnerPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.partnerPage(body(b)));
    }

    @PostMapping("/wms_inventory/v55/callback/pull")
    public Result<Map<String, Object>> callbackPull(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.pullCallbacks(body(b)));
    }

    @PostMapping("/wms_inventory/v55/callback/ack")
    public Result<Map<String, Object>> callbackAck(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.ackCallback(body(b)));
    }

    @PostMapping("/wms_inventory/v55/callback/replay")
    public Result<Map<String, Object>> callbackReplay(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.replayCallback(body(b)));
    }

    @PostMapping("/wms_inventory/v55/callback/page")
    public Result<Map<String, Object>> callbackPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.callbackPage(body(b)));
    }

    // ---------------- M15-1 ERP ----------------

    @PostMapping("/wms_inventory/v55/erp/purchase-in")
    public Result<Map<String, Object>> erpPurchaseIn(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55ErpAdapter.APP_CODE, "ERP_PURCHASE_IN", b));
    }

    @PostMapping("/wms_inventory/v55/erp/purchase-in/receive")
    public Result<Map<String, Object>> erpPurchaseInReceive(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(erp.purchaseInReceive(body(b)));
    }

    @PostMapping("/wms_inventory/v55/erp/master/sync")
    public Result<Map<String, Object>> erpMasterSync(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55ErpAdapter.APP_CODE, "ERP_MASTER", b));
    }

    // ---------------- M15-2 OMS ----------------

    @PostMapping("/wms_inventory/v55/oms/order")
    public Result<Map<String, Object>> omsOrder(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55OmsAdapter.APP_CODE, "OMS_ORDER", b));
    }

    @PostMapping("/wms_inventory/v55/oms/status")
    public Result<Map<String, Object>> omsStatus(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(oms.status(body(b)));
    }

    // ---------------- M15-3 TMS ----------------

    @PostMapping("/wms_inventory/v55/tms/shipment")
    public Result<Map<String, Object>> tmsShipment(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55TmsAdapter.APP_CODE, "TMS_SHIPMENT", b));
    }

    @PostMapping("/wms_inventory/v55/tms/waybill")
    public Result<Map<String, Object>> tmsWaybill(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(tms.waybill(body(b)));
    }

    @PostMapping("/wms_inventory/v55/tms/trace")
    public Result<Map<String, Object>> tmsTrace(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(tms.trace(body(b)));
    }

    @PostMapping("/wms_inventory/v55/tms/trace/page")
    public Result<Map<String, Object>> tmsTracePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(tms.tracePage(body(b)));
    }

    // ---------------- M15-5 SRM ----------------

    @PostMapping("/wms_inventory/v55/srm/appointment")
    public Result<Map<String, Object>> srmAppointment(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55SrmAdapter.APP_CODE, "SRM_APPOINT", b));
    }

    @PostMapping("/wms_inventory/v55/srm/asn")
    public Result<Map<String, Object>> srmAsn(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55SrmAdapter.APP_CODE, "SRM_ASN", b));
    }

    // ---------------- M15-6 电商平台 ----------------

    @PostMapping("/wms_inventory/v55/ecom/order")
    public Result<Map<String, Object>> ecomOrder(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55EcomAdapter.APP_CODE, "ECOM_ORDER", b));
    }

    @PostMapping("/wms_inventory/v55/ecom/shipping")
    public Result<Map<String, Object>> ecomShipping(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(ecom.shipping(body(b)));
    }

    // ---------------- M15-7 门店系统 ----------------

    @PostMapping("/wms_inventory/v55/store/replenish")
    public Result<Map<String, Object>> storeReplenish(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55StoreAdapter.APP_CODE, "STORE_REPLENISH", b));
    }

    @PostMapping("/wms_inventory/v55/store/transfer")
    public Result<Map<String, Object>> storeTransfer(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch(V55StoreAdapter.APP_CODE, "STORE_TRANSFER", b));
    }

    @PostMapping("/wms_inventory/v55/store/transfer/execute")
    public Result<Map<String, Object>> storeTransferExecute(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(store.transferExecute(body(b)));
    }

    // ---------------- M15-12 SOAP ----------------

    @PostMapping("/wms_inventory/v55/soap/invoke")
    public Result<Map<String, Object>> soapInvoke(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(dispatch("APP-V55-SOAP", "SOAP_LEGACY_IN", b));
    }

    @PostMapping("/wms_inventory/v55/soap/log/page")
    public Result<Map<String, Object>> soapLogPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(soap.logPage(body(b)));
    }

    // ---------------- M17-13 / M2-10 通知通道 ----------------

    @PostMapping("/wms_inventory/v55/notify/send")
    public Result<Map<String, Object>> notifySend(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(notify.send(body(b)));
    }

    @PostMapping("/wms_inventory/v55/notify/delivery/page")
    public Result<Map<String, Object>> notifyDeliveryPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(notify.deliveryPage(body(b)));
    }

    @PostMapping("/wms_inventory/v55/notify/retry")
    public Result<Map<String, Object>> notifyRetry(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(notify.retry(body(b)));
    }

    @PostMapping("/wms_inventory/v55/notify/template/page")
    public Result<Map<String, Object>> notifyTemplatePage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.templatePage(body(b)));
    }

    @PostMapping("/wms_inventory/v55/notify/template/save")
    public Result<Map<String, Object>> notifyTemplateSave(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(core.templateSave(body(b)));
    }

    @PostMapping("/wms_inventory/v55/notify/channel/push")
    public Result<Map<String, Object>> notifyChannelPush(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(notify.channelPush(body(b)));
    }

    // ---------------- M4-4 退货出库 ----------------

    @PostMapping("/wms_inventory/v55/returnout/create")
    public Result<Map<String, Object>> returnOutCreate(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(returnOut.create(body(b)));
    }

    @PostMapping("/wms_inventory/v55/returnout/approve")
    public Result<Map<String, Object>> returnOutApprove(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(returnOut.approve(body(b)));
    }

    @PostMapping("/wms_inventory/v55/returnout/execute")
    public Result<Map<String, Object>> returnOutExecute(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(returnOut.execute(body(b)));
    }

    @PostMapping("/wms_inventory/v55/returnout/cancel")
    public Result<Map<String, Object>> returnOutCancel(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(returnOut.cancel(body(b)));
    }

    @PostMapping("/wms_inventory/v55/returnout/page")
    public Result<Map<String, Object>> returnOutPage(@RequestBody(required = false) Map<String, Object> b) {
        return Result.ok(returnOut.page(body(b)));
    }

    @GetMapping("/wms_inventory/v55/returnout/detail")
    public Result<Map<String, Object>> returnOutDetail(@RequestParam("returnNo") String returnNo) {
        return Result.ok(returnOut.detail(returnNo));
    }
}
