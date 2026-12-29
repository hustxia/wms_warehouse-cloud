package com.wms_warehouse.pda.client;

import com.wms_warehouse.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.Map;

/** V3.3 F-03 打印取数：出库域（出库单/包裹/发运单）。 */
@FeignClient(name = "wms-outbound", contextId = "printOutbound", configuration = InternalCallConfig.class)
public interface PrintOutboundClient {

    @GetMapping("/internal/print/data")
    Result<Map<String, Object>> printData(@RequestParam("docType") String docType,
                                         @RequestParam("docId") Long docId);
}
