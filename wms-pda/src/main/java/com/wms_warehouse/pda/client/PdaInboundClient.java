package com.wms_warehouse.pda.client;

import com.wms_warehouse.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** 调 wms-inbound 内部 PDA 端点（签名由 InternalCallConfig 注入）。 */
@FeignClient(name = "wms-inbound", configuration = InternalCallConfig.class)
public interface PdaInboundClient {

    @PostMapping("/internal/pda/receive")
    Result<Map<String, Object>> receive(@RequestBody Map<String, Object> body);

    @PostMapping("/internal/pda/putaway")
    Result<Map<String, Object>> putaway(@RequestBody Map<String, Object> body);
}
