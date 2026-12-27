package com.wms_warehouse.common.flow;

import com.wms_warehouse.common.auth.TokenStore;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.result.Result;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * V3.2 F-08：供业务服务经 HMAC 签名调用的流程内部入口。
 *
 * <p>不复制 FlowService 的审批逻辑，只把调用方的 username 还原成 UserContext
 * （{@code /internal/**} 不走登录过滤器，若不还原则 BuiltinFlowService.checkRole 拿不到 userId）。
 */
@RestController
@RequestMapping("/internal/flow")
public class InternalFlowController {

    @Autowired
    private FlowService flowService;

    @Autowired
    private TokenStore tokenStore;

    @PostMapping("/submit")
    public Result<Void> submit(@RequestBody Map<String, Object> body) {
        withUser(str(body.get("username")), () -> flowService.submit(
                str(body.get("flowCode")), asLong(body.get("bizId")), str(body.get("comment"))));
        return Result.ok();
    }

    @PostMapping("/approve")
    public Result<Void> approve(@RequestBody Map<String, Object> body) {
        withUser(str(body.get("username")), () -> flowService.approve(
                str(body.get("flowCode")), asLong(body.get("bizId")), str(body.get("comment"))));
        return Result.ok();
    }

    @PostMapping("/reject")
    public Result<Void> reject(@RequestBody Map<String, Object> body) {
        withUser(str(body.get("username")), () -> flowService.reject(
                str(body.get("flowCode")), asLong(body.get("bizId")), str(body.get("comment"))));
        return Result.ok();
    }

    @GetMapping("/state")
    public Result<Map<String, Object>> state(@RequestParam("flowCode") String flowCode,
                                             @RequestParam(value = "bizId", required = false) Long bizId,
                                             @RequestParam(value = "username", required = false) String username) {
        final Map<String, Object>[] holder = new Map[1];
        withUser(username, () -> holder[0] = flowService.state(flowCode, bizId));
        return Result.ok(holder[0]);
    }

    @GetMapping("/records")
    public Result<List<FlowRecord>> records(@RequestParam("flowCode") String flowCode,
                                            @RequestParam("bizId") Long bizId,
                                            @RequestParam(value = "username", required = false) String username) {
        final List<FlowRecord>[] holder = new List[1];
        withUser(username, () -> holder[0] = flowService.records(flowCode, bizId));
        return Result.ok(holder[0]);
    }

    @GetMapping("/todo")
    public Result<List<Map<String, Object>>> todo(@RequestParam(value = "username", required = false) String username) {
        final List<Map<String, Object>>[] holder = new List[1];
        withUser(username, () -> holder[0] = flowService.todo());
        return Result.ok(holder[0]);
    }

    @GetMapping("/done")
    public Result<List<Map<String, Object>>> done(@RequestParam(value = "username", required = false) String username) {
        final List<Map<String, Object>>[] holder = new List[1];
        withUser(username, () -> holder[0] = flowService.done());
        return Result.ok(holder[0]);
    }

    private void withUser(String username, Runnable action) {
        try {
            UserContext.setUsername(username == null ? "system" : username);
            UserContext.setUserId(tokenStore.userIdOf(username));
            action.run();
        } finally {
            UserContext.clear();
        }
    }

    private static Long asLong(Object v) {
        return v == null ? null : Long.valueOf(String.valueOf(v));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
