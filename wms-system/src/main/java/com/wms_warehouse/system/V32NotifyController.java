package com.wms_warehouse.system;

import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.result.Result;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** V3.2 F-09：站内通知（铃铛未读数 / 分页 / 已读）与内部投递端点。 */
@RestController
public class V32NotifyController {

    @Autowired
    private V32NotifyService notifyService;

    @PostMapping("/notify/page")
    public Result<Map<String, Object>> page(@RequestBody Map<String, Object> body) {
        Object flag = body.get("readFlag");
        return Result.ok(notifyService.page(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("receiver")), flag == null ? null : Integer.valueOf(String.valueOf(flag))));
    }

    @GetMapping("/notify/unread-count")
    public Result<Map<String, Object>> unread(@RequestParam(value = "receiver", required = false) String receiver) {
        String who = receiver == null || receiver.isBlank() ? UserContext.getUsername() : receiver;
        return Result.ok(notifyService.unread(who));
    }

    @PostMapping("/notify/{id}/read")
    public Result<Map<String, Object>> read(@PathVariable("id") Long id,
                                            @RequestBody(required = false) Map<String, Object> body) {
        String who = body == null ? null : str(body.get("receiver"));
        return Result.ok(notifyService.read(id, who == null ? UserContext.getUsername() : who));
    }

    @PostMapping("/notify/read-all")
    public Result<Map<String, Object>> readAll(@RequestBody(required = false) Map<String, Object> body) {
        String who = body == null ? null : str(body.get("receiver"));
        return Result.ok(notifyService.readAll(who == null ? UserContext.getUsername() : who));
    }

    @PostMapping("/internal/notify")
    public Result<Map<String, Object>> internalSend(@RequestBody Map<String, Object> body) {
        return Result.ok(notifyService.internalSend(body));
    }

    private static Integer num(Object o) {
        return o == null ? null : Integer.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
