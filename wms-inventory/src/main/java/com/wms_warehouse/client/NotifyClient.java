package com.wms_warehouse.client;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

import java.util.Map;

/** V3.2 F-09：经 HMAC 签名投递站内通知（wms-system）。 */
@FeignClient(name = "wms-system", contextId = "notifyClient", path = "/internal", configuration = InternalCallConfig.class)
public interface NotifyClient {

    @PostMapping("/notify")
    Result<Map<String, Object>> send(@RequestBody Map<String, Object> body);

    default int sendAlert(String title, String content, String receivers, Long refId) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("title", title);
        body.put("content", content);
        body.put("msgType", "ALERT");
        body.put("receivers", receivers);
        body.put("refId", refId);
        try {
            Result<Map<String, Object>> res = send(body);
            if (res == null || res.getCode() != 200) {
                throw new BusinessException(res == null ? 40000 : res.getCode(),
                        res == null ? "通知服务无响应" : res.getMsg());
            }
            Object n = res.getData() == null ? 0 : res.getData().get("created");
            return n == null ? 0 : ((Number) n).intValue();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(40000, "通知服务调用失败：" + e.getMessage());
        }
    }
}
