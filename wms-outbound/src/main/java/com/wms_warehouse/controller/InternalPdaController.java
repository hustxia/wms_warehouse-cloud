package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.dto.biz.ShipRequest;
import com.wms_warehouse.service.WmsOutboundBizService;
import com.wms_warehouse.service.WmsWaveBizService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * V3.1 PDA 内部入口：拣货任务确认与发运复用既有业务实现（含 V2.0 事务消息与幂等）。
 * 由 InternalAuthFilter 校验 HMAC 签名；网关不路由 /internal/**。
 */
@RestController
@RequestMapping("/internal/pda")
public class InternalPdaController {

    @Autowired
    private WmsWaveBizService waveBizService;

    @Autowired
    private WmsOutboundBizService outboundBizService;

    @PostMapping("/confirm-task")
    public Result<Map<String, Object>> confirmTask(@RequestBody Map<String, Object> body) {
        Long taskId = Long.valueOf(String.valueOf(body.get("taskId")));
        String requestId = String.valueOf(body.get("requestId"));
        return Result.ok(waveBizService.confirmTask(taskId, requestId));
    }

    @PostMapping("/ship")
    public Result<Map<String, Object>> ship(@RequestBody Map<String, Object> body) {
        ShipRequest req = new ShipRequest();
        req.setRequestId(String.valueOf(body.get("requestId")));
        req.setCarrier(String.valueOf(body.get("carrier")));
        req.setTrackingNo(String.valueOf(body.get("trackingNo")));
        Long orderId = Long.valueOf(String.valueOf(body.get("orderId")));
        return Result.ok(outboundBizService.ship(orderId, req));
    }
}
