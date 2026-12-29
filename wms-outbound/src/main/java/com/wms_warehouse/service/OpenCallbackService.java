package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsOpenApp;
import com.wms_warehouse.entity.WmsOpenCallbackTask;
import com.wms_warehouse.entity.WmsOpenOrderMap;
import com.wms_warehouse.entity.WmsOutboundOrder;
import com.wms_warehouse.mapper.WmsOpenAppMapper;
import com.wms_warehouse.mapper.WmsOpenCallbackTaskMapper;
import com.wms_warehouse.mapper.WmsOpenOrderMapMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.3 F-02 状态回传入队、拉取、确认与重试投递。
 *
 * <p>双模式：{@code PULL} 由外部系统调 {@code GET /open/api/v1/events} 拉取并 ACK；
 * {@code PUSH} 由本服务 POST 到应用配置的回传地址。默认 PULL——
 * 没有回传地址时 PUSH 只会把任务刷成 FAILED，PULL 至少让外部系统能主动取。
 *
 * <p>退避：第 n 次失败等 {@code [1,5,15,60,360]} 分钟，超出取最后一项，达到 maxAttempt 置 FAILED。
 */
@Slf4j
@Service
public class OpenCallbackService {

    private static final int[] BACKOFF_MINUTES = {1, 5, 15, 60, 360};

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @Autowired
    private WmsOpenAppMapper appMapper;

    @Autowired
    private WmsOpenOrderMapMapper mapMapper;

    @Autowired
    private WmsOpenCallbackTaskMapper taskMapper;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private WmsOutboundOrderService orderService;

    /** 内部端点/补偿用：按单据ID补入队（正常路径由 ship/allocate 主动触发） */
    public Map<String, Object> enqueueForOrderById(Long orderId, String event) {
        WmsOutboundOrder order = orderService.getById(orderId);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "出库单不存在：" + orderId);
        }
        int n = enqueueForOrder(order, event);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("orderId", String.valueOf(orderId));
        out.put("event", event);
        out.put("enqueued", n);
        return out;
    }

    /** 按单据入队：只有来自开放接口的单据（有映射）才产生回传任务 */
    public int enqueueForOrder(WmsOutboundOrder order, String event) {
        List<WmsOpenOrderMap> maps = mapMapper.selectList(new LambdaQueryWrapper<WmsOpenOrderMap>()
                .eq(WmsOpenOrderMap::getWmsDocId, order.getId())
                .eq(WmsOpenOrderMap::getDocType, "OUTBOUND"));
        int n = 0;
        for (WmsOpenOrderMap map : maps) {
            if (enqueue(map, order, event)) {
                n++;
            }
        }
        return n;
    }

    /** 单条入队；唯一键冲突（重复事件）返回 false，不抛异常——重复入队不是业务错误 */
    public boolean enqueue(WmsOpenOrderMap map, WmsOutboundOrder order, String event) {
        WmsOpenCallbackTask task = new WmsOpenCallbackTask();
        task.setAppCode(map.getAppCode());
        task.setExtOrderNo(map.getExtOrderNo());
        task.setDocType(map.getDocType());
        task.setWmsDocId(order.getId());
        task.setWmsDocNo(order.getOrderNo());
        task.setEvent(event);
        task.setPayload(buildPayload(map, order, event));
        task.setStatus("PENDING");
        task.setAttempt(0);
        task.setMaxAttempt(5);
        task.setRequestId("cb-" + map.getAppCode() + "-" + order.getId() + "-" + event);
        try {
            taskMapper.insert(task);
        } catch (DuplicateKeyException e) {
            log.debug("回传事件已入队，跳过 app={} doc={} event={}", map.getAppCode(), order.getOrderNo(), event);
            return false;
        }
        mapMapper.update(null, new LambdaUpdateWrapper<WmsOpenOrderMap>()
                .eq(WmsOpenOrderMap::getId, map.getId())
                .set(WmsOpenOrderMap::getExtStatus, event));
        return true;
    }

    private String buildPayload(WmsOpenOrderMap map, WmsOutboundOrder order, String event) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("appCode", map.getAppCode());
        payload.put("extOrderNo", map.getExtOrderNo());
        payload.put("orderNo", order.getOrderNo());
        payload.put("event", event);
        payload.put("status", order.getStatus());
        payload.put("orderType", order.getOrderType());
        payload.put("carrier", order.getCarrier());
        payload.put("trackingNo", order.getTrackingNo());
        payload.put("occurredAt", LocalDateTime.now().withNano(0).toString());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (Exception e) {
            return "{\"event\":\"" + event + "\"}";
        }
    }

    /** PULL：外部系统按应用拉取待投递事件 */
    public Map<String, Object> pull(WmsOpenApp app, String status, int limit) {
        String st = status == null || status.isBlank() ? "PENDING" : status.trim();
        List<WmsOpenCallbackTask> rows = taskMapper.selectList(new LambdaQueryWrapper<WmsOpenCallbackTask>()
                .eq(WmsOpenCallbackTask::getAppCode, app.getAppCode())
                .eq(WmsOpenCallbackTask::getStatus, st)
                .orderByAsc(WmsOpenCallbackTask::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
        List<Map<String, Object>> out = new ArrayList<>();
        for (WmsOpenCallbackTask t : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", String.valueOf(t.getId()));
            row.put("event", t.getEvent());
            row.put("extOrderNo", t.getExtOrderNo());
            row.put("orderNo", t.getWmsDocNo());
            row.put("payload", t.getPayload());
            row.put("status", t.getStatus());
            row.put("attempt", t.getAttempt());
            row.put("createdAt", t.getCreateTime() == null ? null : t.getCreateTime().withNano(0).toString());
            out.add(row);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("appCode", app.getAppCode());
        result.put("callbackMode", app.getCallbackMode());
        result.put("total", out.size());
        result.put("rows", out);
        return result;
    }

    /** PULL 确认：条件 UPDATE 防重复 ACK */
    public Map<String, Object> ack(WmsOpenApp app, Long id) {
        LocalDateTime now = LocalDateTime.now();
        int n = taskMapper.update(null, new LambdaUpdateWrapper<WmsOpenCallbackTask>()
                .eq(WmsOpenCallbackTask::getId, id)
                .eq(WmsOpenCallbackTask::getAppCode, app.getAppCode())
                .eq(WmsOpenCallbackTask::getStatus, "PENDING")
                .set(WmsOpenCallbackTask::getStatus, "SUCCESS")
                .set(WmsOpenCallbackTask::getDeliveredAt, now)
                .set(WmsOpenCallbackTask::getLastAttemptAt, now));
        if (n == 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "事件不存在或已确认");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("status", "SUCCESS");
        out.put("deliveredAt", now.withNano(0).toString());
        return out;
    }

    /** PUSH 投递：逐条独立处理，单条失败不影响其他条 */
    public Map<String, Object> dispatch(int limit) {
        LocalDateTime now = LocalDateTime.now();
        List<WmsOpenCallbackTask> tasks = taskMapper.selectList(new LambdaQueryWrapper<WmsOpenCallbackTask>()
                .eq(WmsOpenCallbackTask::getStatus, "PENDING")
                .and(w -> w.isNull(WmsOpenCallbackTask::getNextRetryAt)
                        .or().le(WmsOpenCallbackTask::getNextRetryAt, now))
                .orderByAsc(WmsOpenCallbackTask::getId)
                .last("LIMIT " + Math.max(1, Math.min(limit, 200))));
        int pushed = 0;
        int skipped = 0;
        int failed = 0;
        List<Map<String, Object>> results = new ArrayList<>();
        for (WmsOpenCallbackTask task : tasks) {
            WmsOpenApp app = appMapper.selectOne(new LambdaQueryWrapper<WmsOpenApp>()
                    .eq(WmsOpenApp::getAppCode, task.getAppCode()).last("LIMIT 1"));
            if (app == null) {
                fail(task, "应用不存在：" + task.getAppCode());
                failed++;
                results.add(resultRow(task, "FAILED", "应用不存在"));
                continue;
            }
            if (!"PUSH".equalsIgnoreCase(app.getCallbackMode())) {
                skipped++;
                results.add(resultRow(task, "SKIPPED", "应用为 PULL 模式，等待外部拉取"));
                continue;
            }
            if (app.getCallbackUrl() == null || app.getCallbackUrl().isBlank()) {
                fail(task, "应用未配置回传地址");
                failed++;
                results.add(resultRow(task, "FAILED", "未配置回传地址"));
                continue;
            }
            try {
                HttpRequest req = HttpRequest.newBuilder(URI.create(app.getCallbackUrl()))
                        .timeout(Duration.ofSeconds(3))
                        .header("Content-Type", "application/json")
                        .header("X-Open-App", app.getAppCode())
                        .header("X-Open-Event", task.getEvent())
                        .POST(HttpRequest.BodyPublishers.ofString(task.getPayload() == null ? "{}" : task.getPayload()))
                        .build();
                HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
                if (resp.statusCode() >= 200 && resp.statusCode() < 300) {
                    taskMapper.update(null, new LambdaUpdateWrapper<WmsOpenCallbackTask>()
                            .eq(WmsOpenCallbackTask::getId, task.getId())
                            .set(WmsOpenCallbackTask::getStatus, "SUCCESS")
                            .set(WmsOpenCallbackTask::getDeliveredAt, LocalDateTime.now())
                            .set(WmsOpenCallbackTask::getLastAttemptAt, LocalDateTime.now())
                            .set(WmsOpenCallbackTask::getLastError, null));
                    pushed++;
                    results.add(resultRow(task, "SUCCESS", "HTTP " + resp.statusCode()));
                } else {
                    fail(task, "HTTP " + resp.statusCode());
                    failed++;
                    results.add(resultRow(task, "FAILED", "HTTP " + resp.statusCode()));
                }
            } catch (Exception e) {
                fail(task, e.getClass().getSimpleName() + ": " + e.getMessage());
                failed++;
                results.add(resultRow(task, "FAILED", String.valueOf(e.getMessage())));
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scanned", tasks.size());
        out.put("pushed", pushed);
        out.put("skipped", skipped);
        out.put("failed", failed);
        out.put("results", results);
        return out;
    }

    /** 人工重投：Failed/Pending → attempt 归零、重试时间清空 */
    public Map<String, Object> retry(Long id) {
        WmsOpenCallbackTask task = taskMapper.selectById(id);
        if (task == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "回传任务不存在");
        }
        if ("SUCCESS".equals(task.getStatus())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "任务已成功，无需重投");
        }
        taskMapper.update(null, new LambdaUpdateWrapper<WmsOpenCallbackTask>()
                .eq(WmsOpenCallbackTask::getId, id)
                .set(WmsOpenCallbackTask::getStatus, "PENDING")
                .set(WmsOpenCallbackTask::getAttempt, 0)
                .set(WmsOpenCallbackTask::getNextRetryAt, null));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("status", "PENDING");
        return out;
    }

    private void fail(WmsOpenCallbackTask task, String error) {
        int attempt = (task.getAttempt() == null ? 0 : task.getAttempt()) + 1;
        int max = task.getMaxAttempt() == null ? 5 : task.getMaxAttempt();
        LambdaUpdateWrapper<WmsOpenCallbackTask> update = new LambdaUpdateWrapper<WmsOpenCallbackTask>()
                .eq(WmsOpenCallbackTask::getId, task.getId())
                .set(WmsOpenCallbackTask::getAttempt, attempt)
                .set(WmsOpenCallbackTask::getLastError, truncate(error))
                .set(WmsOpenCallbackTask::getLastAttemptAt, LocalDateTime.now());
        if (attempt >= max) {
            update.set(WmsOpenCallbackTask::getStatus, "FAILED")
                    .set(WmsOpenCallbackTask::getNextRetryAt, null);
        } else {
            int minutes = BACKOFF_MINUTES[Math.min(attempt - 1, BACKOFF_MINUTES.length - 1)];
            update.set(WmsOpenCallbackTask::getNextRetryAt, LocalDateTime.now().plusMinutes(minutes));
        }
        taskMapper.update(null, update);
    }

    private Map<String, Object> resultRow(WmsOpenCallbackTask task, String result, String detail) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("taskId", String.valueOf(task.getId()));
        row.put("extOrderNo", task.getExtOrderNo());
        row.put("event", task.getEvent());
        row.put("result", result);
        row.put("detail", detail);
        return row;
    }

    private String truncate(String s) {
        if (s == null) {
            return null;
        }
        return s.length() <= 500 ? s : s.substring(0, 500);
    }
}
