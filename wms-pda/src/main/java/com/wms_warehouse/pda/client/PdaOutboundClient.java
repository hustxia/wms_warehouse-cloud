package com.wms_warehouse.pda.client;

import com.wms_warehouse.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** 调 wms-outbound 内部 PDA 端点（签名由 InternalCallConfig 注入）。 */
@FeignClient(name = "wms-outbound", configuration = InternalCallConfig.class)
public interface PdaOutboundClient {

    @PostMapping("/internal/pda/confirm-task")
    Result<Map<String, Object>> confirmTask(@RequestBody Map<String, Object> body);

    @PostMapping("/internal/pda/ship")
    Result<Map<String, Object>> ship(@RequestBody Map<String, Object> body);
}
