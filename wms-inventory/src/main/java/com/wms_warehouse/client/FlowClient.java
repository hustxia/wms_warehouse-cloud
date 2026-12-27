package com.wms_warehouse.client;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.Result;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * V3.2 F-08：跨服务调用 wms-system 的 FlowService（不复制审批规则）。
 * 通过 InternalCallConfig 带 V2.0 HMAC 签名；username 由调用方透传，供审批节点 roleCode 校验。
 */
@FeignClient(name = "wms-system", path = "/internal/flow", configuration = InternalCallConfig.class)
public interface FlowClient {

    @PostMapping("/submit")
    Result<Void> submit(@RequestBody Map<String, Object> body);

    @PostMapping("/approve")
    Result<Void> approve(@RequestBody Map<String, Object> body);

    @PostMapping("/reject")
    Result<Void> reject(@RequestBody Map<String, Object> body);

    @GetMapping("/state")
    Result<Map<String, Object>> state(@RequestParam("flowCode") String flowCode,
                                      @RequestParam("bizId") Long bizId,
                                      @RequestParam("username") String username);

    @GetMapping("/records")
    Result<List<Map<String, Object>>> records(@RequestParam("flowCode") String flowCode,
                                              @RequestParam("bizId") Long bizId,
                                              @RequestParam("username") String username);

    default void call(String action, String flowCode, Long bizId, String comment, String username) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("flowCode", flowCode);
        body.put("bizId", bizId);
        body.put("comment", comment == null ? "" : comment);
        body.put("username", username == null ? "system" : username);
        Result<Void> res;
        try {
            res = switch (action) {
                case "SUBMIT" -> submit(body);
                case "APPROVE" -> approve(body);
                case "REJECT" -> reject(body);
                default -> throw new BusinessException(40000, "不支持的流程动作：" + action);
            };
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(40000, "审批服务调用失败：" + e.getMessage());
        }
        if (res == null || res.getCode() != 200) {
            throw new BusinessException(res == null ? 40000 : res.getCode(),
                    res == null ? "审批服务无响应" : res.getMsg());
        }
    }

    default Map<String, Object> stateOf(String flowCode, Long bizId, String username) {
        try {
            Result<Map<String, Object>> res = state(flowCode, bizId, username);
            if (res == null || res.getCode() != 200) {
                throw new BusinessException(res == null ? 40000 : res.getCode(),
                        res == null ? "审批服务无响应" : res.getMsg());
            }
            return res.getData() == null ? Map.of() : res.getData();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(40000, "审批状态查询失败：" + e.getMessage());
        }
    }

    default List<Map<String, Object>> recordsOf(String flowCode, Long bizId, String username) {
        try {
            Result<List<Map<String, Object>>> res = records(flowCode, bizId, username);
            if (res == null || res.getCode() != 200) {
                throw new BusinessException(res == null ? 40000 : res.getCode(),
                        res == null ? "审批服务无响应" : res.getMsg());
            }
            return res.getData() == null ? List.of() : res.getData();
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(40000, "审批记录查询失败：" + e.getMessage());
        }
    }
}
