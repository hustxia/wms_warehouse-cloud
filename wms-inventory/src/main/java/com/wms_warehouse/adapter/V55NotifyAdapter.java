package com.wms_warehouse.adapter;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.service.V55CoreService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * M17-13 邮件/短信通知 + M2-10 消息通知通道侧适配层。
 *
 * <p>真实邮件网关与短信通道成本待确认，本版使用 MOCK-GATEWAY 模拟通道：
 * 完成模板渲染、通道校验、送达记录（wms_v55_notify_delivery 只追加）与失败重试；
 * 站内信沿用 V3.2 wms_notify_message，不重写。
 */
@Component
public class V55NotifyAdapter implements V55PartnerAdapter {

    public static final String APP_CODE = "APP-V55-NOTIFY";
    private static final List<String> DOC_TYPES = List.of("NOTIFY_SEND");
    private static final List<String> CHANNELS = List.of("EMAIL", "SMS");
    private static final Pattern MOBILE = Pattern.compile("^1[3-9]\\d{9}$");
    private static final String PROVIDER = "MOCK-GATEWAY";

    @Autowired
    private V55CoreService core;

    @Override public String appCode() { return APP_CODE; }
    @Override public String partnerName() { return "邮件/短信通知通道"; }
    @Override public List<String> docTypes() { return DOC_TYPES; }

    @Override
    public Map<String, Object> handle(String docType, Map<String, Object> body) {
        if (!"NOTIFY_SEND".equals(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "通知适配器不支持单据类型：" + docType);
        }
        return send(body);
    }

    /** 单通道邮件/短信发送（requestId 幂等，重复发送不重复写送达记录） */
    public Map<String, Object> send(Map<String, Object> body) {
        String channel = V55CoreService.str(body, "channel");
        String templateCode = V55CoreService.str(body, "templateCode");
        String receiver = V55CoreService.str(body, "receiver");
        if (!CHANNELS.contains(channel) || templateCode == null || receiver == null) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "channel 必须为 EMAIL/SMS，且 templateCode/receiver 必填");
        }
        validateReceiver(channel, receiver);
        Map<String, Object> tpl = core.findTemplate(templateCode, channel);
        Map<String, Object> params = body.get("params") instanceof Map<?, ?> m ? stringMap(m) : Map.of();
        String title = render(String.valueOf(tpl.get("title")), params);
        String content = render(String.valueOf(tpl.get("content")), params);
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_NOTIFY_SEND", () -> {
            String mockStatus = V55CoreService.str(params, "mockStatus");
            if (mockStatus == null || !List.of("SENT", "DELIVERED", "FAILED").contains(mockStatus)) mockStatus = "SENT";
            String reqId = V55CoreService.requireRequestId(V55CoreService.str(body, "requestId"));
            String mockMessageId = "MOCK-" + V55CoreService.payloadHash(
                    Map.of("channel", channel, "receiver", receiver, "requestId", reqId)).substring(0, 16);
            String errorMsg = "FAILED".equals(mockStatus) ? "模拟通道投递失败（可重试）" : null;
            Map<String, Object> delivery = core.appendDelivery(channel, templateCode, receiver,
                    title, content, mockStatus, PROVIDER, mockMessageId, reqId,
                    V55CoreService.str(body, "refDocNo"), errorMsg);
            Map<String, Object> r = new LinkedHashMap<>(delivery);
            r.put("renderedTitle", title);
            r.put("renderedContent", content);
            return r;
        });
    }

    /** 失败送达重试：以新 requestId 追加一条送达记录，不修改原只追加记录 */
    public Map<String, Object> retry(Map<String, Object> body) {
        String deliveryNo = V55CoreService.str(body, "deliveryNo");
        if (deliveryNo == null) throw new BusinessException(BizCode.BIZ_FAIL, "deliveryNo 必填");
        Map<String, Object> original = core.one("SELECT * FROM wms_v55_notify_delivery WHERE delivery_no = ?", deliveryNo);
        if (original == null) throw new BusinessException(BizCode.NOT_FOUND, "送达记录不存在：" + deliveryNo);
        if (!"FAILED".equals(String.valueOf(original.get("status")))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "仅 FAILED 送达记录可重试");
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", V55CoreService.str(body, "requestId"));
        req.put("channel", String.valueOf(original.get("channel")));
        req.put("templateCode", String.valueOf(original.get("template_code")));
        req.put("receiver", String.valueOf(original.get("receiver")));
        req.put("refDocNo", original.get("ref_doc_no") == null ? null : String.valueOf(original.get("ref_doc_no")));
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("mockStatus", V55CoreService.str(body, "mockStatus") == null ? "SENT" : V55CoreService.str(body, "mockStatus"));
        req.put("params", params);
        Map<String, Object> r = send(req);
        r.put("retryOf", deliveryNo);
        return r;
    }

    /** 送达记录分页（只追加表，查询不拼 deleted = 0） */
    public Map<String, Object> deliveryPage(Map<String, Object> body) {
        StringBuilder where = new StringBuilder(" WHERE 1 = 1 ");
        List<Object> args = new ArrayList<>();
        core.appendText(where, args, "channel", V55CoreService.str(body, "channel"), false);
        core.appendText(where, args, "status", V55CoreService.str(body, "status"), false);
        core.appendText(where, args, "template_code", V55CoreService.str(body, "templateCode"), false);
        core.appendText(where, args, "receiver", V55CoreService.str(body, "receiver"), false);
        core.appendText(where, args, "request_id", V55CoreService.str(body, "requestId"), false);
        int total = core.count("SELECT COUNT(*) FROM wms_v55_notify_delivery" + where, args.toArray());
        int pn = V55CoreService.pageNum(body), ps = V55CoreService.pageSize(body);
        List<Map<String, Object>> records = core.rows("SELECT * FROM wms_v55_notify_delivery" + where
                + " ORDER BY operated_at DESC LIMIT ? OFFSET ?", core.concat(args, ps, (pn - 1) * ps));
        return core.pageResult(total, pn, ps, records);
    }

    /** 三通道统一分发：IN_SITE 写 V3.2 wms_notify_message，EMAIL/SMS 走模拟网关并写送达记录 */
    public Map<String, Object> channelPush(Map<String, Object> body) {
        String channel = V55CoreService.str(body, "channel");
        String templateCode = V55CoreService.str(body, "templateCode");
        String receiver = V55CoreService.str(body, "receiver");
        Map<String, Object> receivers = body.get("receivers") instanceof Map<?, ?> rm ? stringMap(rm) : Map.of();
        if (templateCode == null || (receiver == null && receivers.isEmpty())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "templateCode/receiver 必填");
        }
        List<String> targets = "ALL".equals(channel)
                ? List.of("IN_SITE", "EMAIL", "SMS") : List.of(channel == null ? "IN_SITE" : channel);
        for (String c : targets) {
            if (!List.of("IN_SITE", "EMAIL", "SMS").contains(c)) {
                throw new BusinessException(BizCode.BIZ_FAIL, "channel 必须为 IN_SITE/EMAIL/SMS/ALL");
            }
        }
        Map<String, Object> params = body.get("params") instanceof Map<?, ?> m ? stringMap(m) : Map.of();
        return core.idempotent(V55CoreService.str(body, "requestId"), "V55_CHANNEL_PUSH", () -> {
            String reqId = V55CoreService.requireRequestId(V55CoreService.str(body, "requestId"));
            List<Map<String, Object>> results = new ArrayList<>();
            for (String c : targets) {
                String target = V55CoreService.str(receivers, c);
                if (target == null) target = receiver;
                if (target == null) {
                    throw new BusinessException(BizCode.BIZ_FAIL, "通道 " + c + " 缺少接收人（传 receiver 或 receivers." + c + "）");
                }
                Map<String, Object> tpl = core.findTemplate(templateCode, c);
                String title = render(String.valueOf(tpl.get("title")), params);
                String content = render(String.valueOf(tpl.get("content")), params);
                if ("IN_SITE".equals(c)) {
                    long id = IdWorker.getId();
                    String msgNo = V55CoreService.nextNo("NM");
                    core.update("""
                            INSERT INTO wms_notify_message
                              (id, msg_no, title, content, msg_type, ref_id, receiver, read_flag,
                               create_by, create_time, update_by, update_time, deleted)
                            VALUES (?, ?, ?, ?, 'SYSTEM', NULL, ?, 0, ?, NOW(), ?, NOW(), 0)
                            """, id, msgNo, title, content, target,
                            V55CoreService.operator(), V55CoreService.operator());
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("channel", "IN_SITE");
                    r.put("receiver", target);
                    r.put("msgNo", msgNo);
                    r.put("status", "SENT");
                    r.put("title", title);
                    results.add(r);
                } else {
                    validateReceiver(c, target);
                    String mockMessageId = "MOCK-" + V55CoreService.payloadHash(
                            Map.of("channel", c, "receiver", target, "requestId", reqId)).substring(0, 16);
                    Map<String, Object> delivery = core.appendDelivery(c, templateCode, target,
                            title, content, "SENT", PROVIDER, mockMessageId, reqId + ":" + c,
                            V55CoreService.str(body, "refDocNo"), null);
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("channel", c);
                    r.put("receiver", target);
                    r.put("deliveryNo", String.valueOf(delivery.get("delivery_no")));
                    r.put("status", "SENT");
                    r.put("title", title);
                    results.add(r);
                }
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("results", results);
            out.put("channelCount", results.size());
            return out;
        });
    }

    private void validateReceiver(String channel, String receiver) {
        if ("EMAIL".equals(channel) && (!receiver.contains("@") || receiver.startsWith("@") || receiver.endsWith("@"))) {
            throw new BusinessException(BizCode.BIZ_FAIL, "EMAIL 通道 receiver 必须为邮箱：" + receiver);
        }
        if ("SMS".equals(channel) && !MOBILE.matcher(receiver).matches()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SMS 通道 receiver 必须为 11 位手机号：" + receiver);
        }
    }

    private static String render(String template, Map<String, Object> params) {
        String out = template;
        for (Map.Entry<String, Object> e : params.entrySet()) {
            out = out.replace("${" + e.getKey() + "}", String.valueOf(e.getValue()));
        }
        return out;
    }

    private static Map<String, Object> stringMap(Map<?, ?> m) {
        Map<String, Object> out = new LinkedHashMap<>();
        m.forEach((k, v) -> out.put(String.valueOf(k), v));
        return out;
    }
}
