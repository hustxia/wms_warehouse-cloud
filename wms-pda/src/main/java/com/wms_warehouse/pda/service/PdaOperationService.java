package com.wms_warehouse.pda.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.wms_warehouse.common.context.UserContext;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.client.PdaInboundClient;
import com.wms_warehouse.pda.client.PdaOutboundClient;
import com.wms_warehouse.pda.entity.WmsPdaCheckRecord;
import com.wms_warehouse.pda.mapper.WmsPdaCheckRecordMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.1 F-05~F-08：PDA 收货 / 上架 / 拣货 / 复核 / 发运。
 *
 * <p>所有库存与单据写操作均经 V2.0 HMAC 签名 Feign 调既有业务服务，PDA 只写任务池与复核记录，
 * 保证库存唯一写入口与 requestId 幂等不被绕过。
 */
@Service
public class PdaOperationService {

    @Autowired
    private PdaScanService scanService;

    @Autowired
    private TaskPoolService taskPoolService;

    @Autowired
    private PdaInboundClient inboundClient;

    @Autowired
    private PdaOutboundClient outboundClient;

    @Autowired
    private WmsPdaCheckRecordMapper checkMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WmsIdempotentService idempotentService;

    /**
     * 幂等回放必须在扫码防错之前判定：业务已成功后剩余量已扣减，
     * 若先 verify 再回放，重复 requestId 会被误判为「数量超出剩余」。
     */
    private Map<String, Object> replayOrNull(String requestId) {
        Map<String, Object> finished = idempotentService.findFinished(requestId);
        return finished == null ? null : finished;
    }

    public Map<String, Object> receive(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Map<String, Object> replay = replayOrNull(requestId);
        if (replay != null) return replay;
        Long orderId = num(body.get("orderId"));
        BigDecimal qty = dec(body.get("qty"));
        Map<String, Object> matched = scanService.verify("RECEIVE", orderId, null,
                str(body.get("skuBarcode")), str(body.get("locationCode")), str(body.get("batchNo")), qty);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", matched.get("itemId"));
        item.put("receivedQty", qty);
        item.put("batchNo", body.get("batchNo"));
        item.put("expiryDate", body.get("expiryDate"));

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", requestId);
        req.put("orderId", orderId);
        req.put("items", List.of(item));
        Map<String, Object> data = unwrap(inboundClient.receive(req));
        return withMatched(data, matched);
    }

    public Map<String, Object> putaway(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Map<String, Object> replay = replayOrNull(requestId);
        if (replay != null) return replay;
        Long orderId = num(body.get("orderId"));
        BigDecimal qty = dec(body.get("qty"));
        String locationCode = requireStr(body, "locationCode");
        Long locationId = scanService.lookupLocation(locationCode);
        Map<String, Object> matched = scanService.verify("PUTAWAY", orderId, null,
                str(body.get("skuBarcode")), locationCode, str(body.get("batchNo")), qty);

        Map<String, Object> item = new LinkedHashMap<>();
        item.put("itemId", matched.get("itemId"));
        item.put("locationId", String.valueOf(locationId));
        item.put("putawayQty", qty);

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", requestId);
        req.put("orderId", orderId);
        req.put("items", List.of(item));
        Map<String, Object> data = unwrap(inboundClient.putaway(req));
        data.put("poolStatus", taskPoolService.finish(num(body.get("poolId"))));
        return withMatched(data, matched);
    }

    public Map<String, Object> pick(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Map<String, Object> replay = replayOrNull(requestId);
        if (replay != null) return replay;
        Long taskId = num(body.get("taskId"));
        BigDecimal qty = dec(body.get("qty"));
        Map<String, Object> matched = scanService.verify("PICK", num(body.get("orderId")), taskId,
                str(body.get("skuBarcode")), str(body.get("locationCode")), str(body.get("batchNo")), qty);

        Map<String, Object> req = new LinkedHashMap<>();
        req.put("taskId", taskId);
        req.put("requestId", requestId);
        Map<String, Object> data = unwrap(outboundClient.confirmTask(req));
        data.put("poolStatus", taskPoolService.finish(num(body.get("poolId"))));
        return withMatched(data, matched);
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> check(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Long orderId = num(body.get("orderId"));
        WmsPdaCheckRecord replay = checkMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query
                .LambdaQueryWrapper<WmsPdaCheckRecord>().eq(WmsPdaCheckRecord::getRequestId, requestId));
        if (replay != null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("checkNo", replay.getCheckNo());
            out.put("status", replay.getStatus());
            out.put("checkedQty", replay.getCheckedQty());
            out.put("mismatches", List.of());
            out.put("replayed", true);
            return out;
        }
        List<?> scans = body.get("scans") instanceof List<?> l ? l : List.of();
        if (scans.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "复核扫描明细不能为空");
        }
        BigDecimal checkedQty = BigDecimal.ZERO;
        List<Map<String, Object>> details = new ArrayList<>();
        List<String> mismatches = new ArrayList<>();
        for (Object element : scans) {
            Map<?, ?> scan = (Map<?, ?>) element;
            try {
                Map<String, Object> matched = scanService.verify("CHECK", orderId, null,
                        str(scan.get("skuBarcode")), null, str(scan.get("batchNo")), dec(scan.get("qty")));
                checkedQty = checkedQty.add(dec(scan.get("qty")));
                details.add(Map.of("skuCode", matched.get("skuCode"), "qty", scan.get("qty"), "result", "OK"));
            } catch (BusinessException e) {
                mismatches.add(e.getMessage());
                details.add(Map.of("skuBarcode", String.valueOf(scan.get("skuBarcode")),
                        "qty", scan.get("qty"), "result", e.getMessage()));
            }
        }
        boolean passed = mismatches.isEmpty();
        String checkNo = "CHK-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + "-" + String.format("%04d", IdWorker.getId() % 10000);
        String orderNo = jdbcTemplate.queryForObject(
                "SELECT order_no FROM wms_outbound_order WHERE id=?", String.class, orderId);
        WmsPdaCheckRecord record = new WmsPdaCheckRecord();
        record.setCheckNo(checkNo);
        record.setOrderId(orderId);
        record.setOrderNo(orderNo);
        record.setChecker(UserContext.getUsername() == null ? "pda" : UserContext.getUsername());
        record.setRequestId(requestId);
        record.setCheckedQty(checkedQty);
        record.setStatus(passed ? "PASSED" : "FAILED");
        record.setDetailJson(details.toString());
        record.setCheckedAt(LocalDateTime.now());
        checkMapper.insert(record);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("checkNo", checkNo);
        out.put("status", record.getStatus());
        out.put("checkedQty", checkedQty.stripTrailingZeros().toPlainString());
        out.put("mismatches", mismatches);
        return out;
    }

    public Map<String, Object> ship(Map<String, Object> body) {
        String requestId = requireStr(body, "requestId");
        Map<String, Object> replay = replayOrNull(requestId);
        if (replay != null) return replay;
        Long orderId = num(body.get("orderId"));
        List<String> passed = jdbcTemplate.queryForList(
                "SELECT check_no FROM wms_pda_check_record WHERE order_id=? AND status='PASSED' AND deleted=0 "
                        + "ORDER BY checked_at DESC LIMIT 1", String.class, orderId);
        if (passed.isEmpty()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "未完成复核，禁止发运");
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("requestId", requestId);
        req.put("orderId", orderId);
        req.put("carrier", requireStr(body, "carrier"));
        req.put("trackingNo", requireStr(body, "trackingNo"));
        Map<String, Object> data = unwrap(outboundClient.ship(req));
        data.put("checkNo", passed.get(0));
        return data;
    }

    private static Map<String, Object> withMatched(Map<String, Object> data, Map<String, Object> matched) {
        Map<String, Object> copy = new LinkedHashMap<>(data);
        copy.put("scanMatched", matched);
        return copy;
    }

    private static Map<String, Object> unwrap(Result<Map<String, Object>> result) {
        if (result == null || result.getCode() != 200) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    result == null ? "下游服务无响应" : "下游服务拒绝：" + result.getMsg());
        }
        return result.getData() == null ? new LinkedHashMap<>() : result.getData();
    }

    private static String requireStr(Map<String, Object> body, String key) {
        Object v = body.get(key);
        if (v == null || String.valueOf(v).isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, key + " 不能为空");
        }
        return String.valueOf(v).trim();
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long num(Object o) {
        return o == null ? null : Long.valueOf(String.valueOf(o));
    }

    private static BigDecimal dec(Object o) {
        return o == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(o));
    }
}
