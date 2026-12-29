package com.wms_warehouse.controller;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.dto.open.OpenOrderRequest;
import com.wms_warehouse.entity.WmsOpenApp;
import com.wms_warehouse.service.OpenApiService;
import com.wms_warehouse.service.OpenApiVerifier;
import com.wms_warehouse.service.OpenCallbackService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V3.3 F-01/F-02 开放接口（外部系统调用，无登录态）。
 *
 * <p>鉴权由 {@link OpenApiVerifier} 用应用密钥完成；本类刻意不注册 {@code ApiPermContributor}，
 * 否则登录态权限点会把这组端点当成「未映射的写端点」直接拒绝。
 */
@RestController
public class OpenApiController {

    @Autowired
    private OpenApiVerifier verifier;

    @Autowired
    private OpenApiService openApiService;

    @Autowired
    private OpenCallbackService callbackService;

    @PostMapping("/open/api/v1/outbound/orders")
    public Result<Map<String, Object>> placeOrder(@RequestBody OpenOrderRequest body,
                                                  HttpServletRequest request) {
        // 先验签再校验请求体：@Valid 在参数解析阶段就会执行，会把「缺签名头」的请求
        // 报成字段错误，既误导外部系统也让未授权请求探到字段规则。
        WmsOpenApp app = verifier.verify(request);
        return Result.ok(openApiService.placeOrder(app, body));
    }

    @PostMapping("/open/api/v1/outbound/orders/{extOrderNo}/cancel")
    public Result<Map<String, Object>> cancel(@PathVariable("extOrderNo") String extOrderNo,
                                              @RequestBody(required = false) Map<String, Object> body,
                                              HttpServletRequest request) {
        WmsOpenApp app = verifier.verify(request);
        Object requestId = body == null ? null : body.get("requestId");
        if (requestId == null || String.valueOf(requestId).isBlank()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 不能为空");
        }
        Object reason = body.get("reason");
        return Result.ok(openApiService.cancelOrder(app, extOrderNo, String.valueOf(requestId),
                reason == null ? null : String.valueOf(reason)));
    }

    @GetMapping("/open/api/v1/outbound/orders/{extOrderNo}")
    public Result<Map<String, Object>> query(@PathVariable("extOrderNo") String extOrderNo,
                                             HttpServletRequest request) {
        WmsOpenApp app = verifier.verify(request);
        return Result.ok(openApiService.queryOrder(app, extOrderNo));
    }

    @GetMapping("/open/api/v1/events")
    public Result<Map<String, Object>> events(@RequestParam(value = "status", required = false) String status,
                                              @RequestParam(value = "limit", required = false, defaultValue = "50") int limit,
                                              HttpServletRequest request) {
        WmsOpenApp app = verifier.verify(request);
        return Result.ok(callbackService.pull(app, status, limit));
    }

    @PostMapping("/open/api/v1/events/{id}/ack")
    public Result<Map<String, Object>> ack(@PathVariable("id") Long id, HttpServletRequest request) {
        WmsOpenApp app = verifier.verify(request);
        return Result.ok(callbackService.ack(app, id));
    }
}
