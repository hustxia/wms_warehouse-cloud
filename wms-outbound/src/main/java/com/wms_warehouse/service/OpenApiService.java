package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.wms_warehouse.client.MasterClient;
import com.wms_warehouse.common.api.SkuInfo;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.dto.biz.AllocateRequest;
import com.wms_warehouse.dto.open.OpenOrderRequest;
import com.wms_warehouse.entity.WmsOpenApp;
import com.wms_warehouse.entity.WmsOpenCallbackTask;
import com.wms_warehouse.entity.WmsOpenOrderMap;
import com.wms_warehouse.entity.WmsOutboundOrder;
import com.wms_warehouse.entity.WmsOutboundOrderItem;
import com.wms_warehouse.mapper.WmsOpenCallbackTaskMapper;
import com.wms_warehouse.mapper.WmsOpenOrderMapMapper;
import com.wms_warehouse.service.WmsOutboundBizService;
import com.wms_warehouse.service.WmsOutboundOrderItemService;
import com.wms_warehouse.service.WmsOutboundOrderService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.3 F-01 开放接口：外部下单 / 取消 / 查询。
 *
 * <p><b>为什么建单与分配分开两段</b>：分配要跨服务调库存（Feign），如果和建单挤在同一个事务里，
 * 分配失败会把「单据已收下」也一起回滚——外部系统会以为整个请求没成功而反复重推。
 * 现实语义是「单先收下，货不够进缺货池」，所以建单一个事务、分配一个事务。
 *
 * <p><b>重复推送三层防线</b>：requestId 幂等表 → 外部单号映射唯一键 → payload 摘要比对。
 * 前两层挡重复，第三层挡「同单号不同内容」的静默改单。
 */
@Slf4j
@Service
public class OpenApiService {

    private static final String DOC_TYPE = "OUTBOUND";

    /** 单货主模型下的兜底货主（V1.0 验收基线数据 owner_id） */
    private static final Long DEFAULT_OWNER_ID = 1001L;

    @Autowired
    private WmsOpenOrderMapMapper mapMapper;

    @Autowired
    private WmsOpenCallbackTaskMapper taskMapper;

    @Autowired
    private WmsOutboundOrderService orderService;

    @Autowired
    private WmsOutboundOrderItemService itemService;

    @Autowired
    private WmsOutboundBizService bizService;

    @Autowired
    private MasterClient masterClient;

    @Autowired
    private WmsIdempotentService idempotentService;

    @Autowired
    private OpenCallbackService callbackService;

    @Autowired
    private TransactionTemplate transactionTemplate;

    /** 下单 + 自动分配 */
    public Map<String, Object> placeOrder(WmsOpenApp app, OpenOrderRequest request) {
        validateOrderRequest(request);
        String payloadHash = payloadHash(app.getAppCode(), request);
        Map<String, Object> finished = idempotentService.findFinished(request.getRequestId());
        if (finished != null) {
            finished.put("duplicated", true);
            return finished;
        }

        WmsOpenOrderMap existing = findMap(app.getAppCode(), request.getExtOrderNo());
        if (existing != null) {
            if (!payloadHash.equals(existing.getPayloadHash())) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "外部单号已存在且内容不一致：" + request.getExtOrderNo() + "，如需改单请先取消再重下");
            }
            Map<String, Object> result = buildResult(app.getAppCode(), existing.getWmsDocId(), true);
            idempotentService.finish(request.getRequestId(), result);
            return result;
        }

        WmsOutboundOrder created;
        try {
            created = transactionTemplate.execute(status -> doCreateOrder(app, request, payloadHash));
        } catch (DuplicateKeyException e) {
            // 并发推送同一外部单号：唯一键挡下后按「已存在」回放
            WmsOpenOrderMap raced = findMap(app.getAppCode(), request.getExtOrderNo());
            if (raced == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "该外部单号正在处理中，请稍后重试");
            }
            if (!payloadHash.equals(raced.getPayloadHash())) {
                throw new BusinessException(BizCode.BIZ_FAIL, "外部单号已存在且内容不一致：" + request.getExtOrderNo());
            }
            Map<String, Object> result = buildResult(app.getAppCode(), raced.getWmsDocId(), true);
            idempotentService.finish(request.getRequestId(), result);
            return result;
        }

        // 分配在独立事务里：库存不足是正常业务态，不能把已经建好的单一起回滚
        String allocationError = null;
        if (created != null) {
            try {
                AllocateRequest allocateRequest = new AllocateRequest();
                allocateRequest.setRequestId("open-alloc-" + request.getRequestId());
                bizService.allocate(created.getId(), allocateRequest);
            } catch (BusinessException e) {
                allocationError = e.getMessage();
                log.warn("开放接口下单后自动分配失败 extOrderNo={} 原因={}", request.getExtOrderNo(), e.getMessage());
            }
        }

        Map<String, Object> result = buildResult(app.getAppCode(), created == null ? null : created.getId(), false);
        if (allocationError != null) {
            result.put("allocationStatus", "FAILED");
            result.put("allocationError", allocationError);
        }
        if (created != null && (!"CREATED".equals(result.get("status")))) {
            WmsOutboundOrder fresh = orderService.getById(created.getId());
            // 事件取值固定为 ALLOCATED/PICKED/SHIPPED/CANCELLED；缺货单状态是 PARTIAL，但事件语义是「已（部分）分配」
            String event = "PARTIAL".equals(fresh.getStatus()) ? "ALLOCATED" : fresh.getStatus();
            callbackService.enqueueForOrder(fresh, event);
            // 摘要必须取入队后的最新状态，否则下单响应里回调永远是 null
            result.put("callback", callbackSummary(app.getAppCode(), created.getId()));
        }
        idempotentService.finish(request.getRequestId(), result);
        return result;
    }

    /** 请求体显式校验（放在验签之后执行，不用 @Valid 以免参数解析阶段先报字段错误） */
    private void validateOrderRequest(OpenOrderRequest request) {
        if (request == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "请求体不能为空");
        }
        if (request.getExtOrderNo() == null || request.getExtOrderNo().isBlank()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "extOrderNo 不能为空");
        }
        if (request.getRequestId() == null || request.getRequestId().isBlank()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 不能为空");
        }
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "明细不能为空");
        }
        for (OpenOrderRequest.Item item : request.getItems()) {
            if (item == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "明细不能为空");
            }
            boolean noCode = item.getSkuCode() == null || item.getSkuCode().isBlank();
            if (noCode && item.getSkuId() == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "明细 skuCode 或 skuId 必填");
            }
            if (item.getQty() == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "明细数量不能为空");
            }
            if (item.getQty().compareTo(BigDecimal.ZERO) <= 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "明细数量必须大于 0");
            }
        }
    }

    /** 取消：仅未拣货可取消；已分配先释放占用，再条件更新为 CANCELLED */
    public Map<String, Object> cancelOrder(WmsOpenApp app, String extOrderNo, String requestId, String reason) {
        Map<String, Object> result = transactionTemplate.execute(status -> {
            Map<String, Object> replay = idempotentService.beginOrReplay(requestId, "OPEN_CANCEL", extOrderNo);
            if (replay != null) {
                replay.put("duplicated", true);
                return replay;
            }
            WmsOpenOrderMap map = findMap(app.getAppCode(), extOrderNo);
            if (map == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "外部单号不存在：" + extOrderNo);
            }
            WmsOutboundOrder order = orderService.getById(map.getWmsDocId());
            if (order == null) {
                throw new BusinessException(BizCode.NOT_FOUND, "WMS 单据不存在：" + map.getWmsDocNo());
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("extOrderNo", extOrderNo);
            out.put("orderNo", order.getOrderNo());
            if ("CANCELLED".equals(order.getStatus())) {
                out.put("status", "CANCELLED");
                out.put("released", false);
                out.put("duplicated", true);
                idempotentService.finish(requestId, out);
                return out;
            }
            if (!"CREATED".equals(order.getStatus()) && !"PARTIAL".equals(order.getStatus())
                    && !"ALLOCATED".equals(order.getStatus())) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "当前状态不允许取消（" + order.getStatus() + "），已拣货或已发运的单据不能外部取消");
            }
            boolean released = false;
            if ("ALLOCATED".equals(order.getStatus()) || "PARTIAL".equals(order.getStatus())) {
                // 先释放占用（cancelAllocate 内部把单据状态移回 CREATED），再统一置 CANCELLED
                bizService.cancelAllocate(order.getId(), "open-cancel-" + requestId);
                released = true;
            }
            // 条件 UPDATE 用 in(未拣货态)：cancelAllocate 已把 ALLOCATED/PARTIAL 改回 CREATED，
            // 与 CREATED 一起匹配，避免「释放后重新读状态」的时序问题
            boolean cancelled = orderService.update(null, new LambdaUpdateWrapper<WmsOutboundOrder>()
                    .eq(WmsOutboundOrder::getId, order.getId())
                    .in(WmsOutboundOrder::getStatus, "CREATED", "PARTIAL", "ALLOCATED")
                    .set(WmsOutboundOrder::getStatus, "CANCELLED"));
            if (!cancelled) {
                throw new BusinessException(BizCode.BIZ_FAIL, "当前状态不允许取消，请刷新后重试");
            }
            out.put("status", "CANCELLED");
            out.put("released", released);
            out.put("reason", reason == null ? "" : reason);
            out.put("duplicated", false);
            idempotentService.finish(requestId, out);
            return out;
        });
        WmsOpenOrderMap map = findMap(app.getAppCode(), extOrderNo);
        if (map != null) {
            WmsOutboundOrder order = orderService.getById(map.getWmsDocId());
            if (order != null && "CANCELLED".equals(order.getStatus())) {
                callbackService.enqueueForOrder(order, "CANCELLED");
            }
        }
        return result;
    }

    /** 状态查询：单据 + 明细数量 + 最近回传情况 */
    public Map<String, Object> queryOrder(WmsOpenApp app, String extOrderNo) {
        WmsOpenOrderMap map = findMap(app.getAppCode(), extOrderNo);
        if (map == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "外部单号不存在：" + extOrderNo);
        }
        return buildResult(app.getAppCode(), map.getWmsDocId(), false);
    }

    private WmsOutboundOrder doCreateOrder(WmsOpenApp app, OpenOrderRequest request, String payloadHash) {
        Map<String, Object> replay = idempotentService.beginOrReplay(
                request.getRequestId(), "OPEN_ORDER", request.getExtOrderNo());
        if (replay != null) {
            // 极端并发：同一 requestId 已在别处占位并完成
            WmsOutboundOrder order = new WmsOutboundOrder();
            order.setId(Long.valueOf(String.valueOf(replay.get("orderId"))));
            order.setOrderNo(String.valueOf(replay.get("orderNo")));
            order.setStatus(String.valueOf(replay.get("status")));
            return order;
        }
        Long warehouseId = request.getWarehouseId() != null ? request.getWarehouseId() : app.getWarehouseId();
        if (warehouseId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "未指定仓库，且应用未配置默认仓库");
        }
        List<Long> skuIds = new ArrayList<>();
        for (OpenOrderRequest.Item item : request.getItems()) {
            if (item.getSkuId() != null) {
                skuIds.add(item.getSkuId());
                continue;
            }
            if (item.getSkuCode() == null || item.getSkuCode().isBlank()) {
                throw new BusinessException(BizCode.BIZ_FAIL, "明细必须提供 skuCode 或 skuId");
            }
            SkuInfo info = masterClient.requireSkuByCode(item.getSkuCode());
            skuIds.add(info.getId());
        }

        WmsOutboundOrder order = new WmsOutboundOrder();
        order.setOrderNo(QtyUtils.nextNo("OB"));
        order.setOrderType(request.getOrderType() == null || request.getOrderType().isBlank()
                ? "SALES" : request.getOrderType());
        order.setWarehouseId(warehouseId);
        // wms_outbound_order.owner_id 非空且无默认值；当前是单货主模型（多货主排到 V4.0），
        // 外部未指定货主时落到验收基线货主 1001，避免 NOT NULL 直接 500
        order.setOwnerId(request.getOwnerId() != null ? request.getOwnerId() : DEFAULT_OWNER_ID);
        order.setCustomerId(request.getCustomerId());
        order.setRefNo(request.getExtOrderNo());
        order.setStatus("CREATED");
        order.setPriority(request.getPriority() == null ? 5 : request.getPriority());
        order.setCarrier(request.getCarrier());
        order.setCreatedAt(LocalDateTime.now());
        order.setUpdatedAt(LocalDateTime.now());
        orderService.save(order);

        for (int i = 0; i < request.getItems().size(); i++) {
            OpenOrderRequest.Item reqItem = request.getItems().get(i);
            WmsOutboundOrderItem item = new WmsOutboundOrderItem();
            item.setOrderId(order.getId());
            item.setLineNo(i + 1);
            item.setSkuId(skuIds.get(i));
            item.setOrderQty(QtyUtils.requirePositive(reqItem.getQty(), "第 " + (i + 1) + " 行数量"));
            item.setAllocatedQty(BigDecimal.ZERO);
            item.setPickedQty(BigDecimal.ZERO);
            item.setShippedQty(BigDecimal.ZERO);
            item.setStatus("PENDING");
            itemService.save(item);
        }

        WmsOpenOrderMap map = new WmsOpenOrderMap();
        map.setAppCode(app.getAppCode());
        map.setExtOrderNo(request.getExtOrderNo());
        map.setDocType(DOC_TYPE);
        map.setWmsDocId(order.getId());
        map.setWmsDocNo(order.getOrderNo());
        map.setExtStatus("CREATED");
        map.setPayloadHash(payloadHash);
        map.setRequestId(request.getRequestId());
        map.setRemark(request.getRemark());
        mapMapper.insert(map);
        return order;
    }

    private Map<String, Object> buildResult(String appCode, Long orderId, boolean duplicated) {
        WmsOutboundOrder order = orderId == null ? null : orderService.getById(orderId);
        if (order == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "WMS 单据不存在");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        // 对外契约是「外部单号」：优先取映射表，历史上手工建的单（无映射）才回退 ref_no
        String extNo = order.getRefNo();
        if (appCode != null) {
            WmsOpenOrderMap map = mapMapper.selectOne(new LambdaQueryWrapper<WmsOpenOrderMap>()
                    .eq(WmsOpenOrderMap::getAppCode, appCode)
                    .eq(WmsOpenOrderMap::getWmsDocId, order.getId())
                    .eq(WmsOpenOrderMap::getDocType, DOC_TYPE)
                    .last("LIMIT 1"));
            if (map != null && map.getExtOrderNo() != null) {
                extNo = map.getExtOrderNo();
            }
        }
        result.put("extOrderNo", extNo);
        result.put("orderId", String.valueOf(order.getId()));
        result.put("orderNo", order.getOrderNo());
        result.put("status", order.getStatus());
        result.put("orderType", order.getOrderType());
        result.put("priority", order.getPriority());
        result.put("carrier", order.getCarrier());
        result.put("trackingNo", order.getTrackingNo());
        result.put("duplicated", duplicated);
        List<Map<String, Object>> items = new ArrayList<>();
        BigDecimal shortage = BigDecimal.ZERO;
        for (WmsOutboundOrderItem item : itemService.list(new LambdaQueryWrapper<WmsOutboundOrderItem>()
                .eq(WmsOutboundOrderItem::getOrderId, order.getId())
                .orderByAsc(WmsOutboundOrderItem::getLineNo))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", String.valueOf(item.getId()));
            row.put("skuId", String.valueOf(item.getSkuId()));
            row.put("orderQty", item.getOrderQty());
            row.put("allocatedQty", QtyUtils.nz(item.getAllocatedQty()));
            row.put("pickedQty", QtyUtils.nz(item.getPickedQty()));
            row.put("shippedQty", QtyUtils.nz(item.getShippedQty()));
            items.add(row);
            shortage = shortage.add(QtyUtils.nz(item.getOrderQty()).subtract(QtyUtils.nz(item.getAllocatedQty())));
        }
        result.put("items", items);
        // 合同口径：有缺口统一报 SHORTAGE（单据状态仍是 PARTIAL/CREATED），外部只需认一个值
        result.put("allocationStatus", shortage.signum() > 0 ? "SHORTAGE" : order.getStatus());
        result.put("shortageQty", shortage.signum() > 0 ? shortage : BigDecimal.ZERO);
        result.put("callback", callbackSummary(appCode, order.getId()));
        return result;
    }

    /** 最近一条回传任务的摘要（下单响应 / 状态查询共用同一口径） */
    private Map<String, Object> callbackSummary(String appCode, Long orderId) {
        Map<String, Object> callback = new LinkedHashMap<>();
        WmsOpenCallbackTask latest = appCode == null || orderId == null ? null : taskMapper.selectOne(
                new LambdaQueryWrapper<WmsOpenCallbackTask>()
                        .eq(WmsOpenCallbackTask::getAppCode, appCode)
                        .eq(WmsOpenCallbackTask::getWmsDocId, orderId)
                        .orderByDesc(WmsOpenCallbackTask::getId).last("LIMIT 1"));
        callback.put("status", latest == null ? null : latest.getStatus());
        callback.put("attempt", latest == null ? 0 : latest.getAttempt());
        callback.put("lastError", latest == null ? null : latest.getLastError());
        return callback;
    }

    private WmsOpenOrderMap findMap(String appCode, String extOrderNo) {
        return mapMapper.selectOne(new LambdaQueryWrapper<WmsOpenOrderMap>()
                .eq(WmsOpenOrderMap::getAppCode, appCode)
                .eq(WmsOpenOrderMap::getExtOrderNo, extOrderNo)
                .eq(WmsOpenOrderMap::getDocType, DOC_TYPE)
                .last("LIMIT 1"));
    }

    /** 内容摘要：用于识别「同外部单号但内容变了」的推送，明细按 SKU 排序保证与顺序无关 */
    private String payloadHash(String appCode, OpenOrderRequest request) {
        StringBuilder sb = new StringBuilder();
        sb.append(appCode).append('|').append(request.getExtOrderNo()).append('|')
                .append(request.getWarehouseId()).append('|').append(request.getOwnerId()).append('|')
                .append(request.getCustomerId()).append('|').append(request.getOrderType()).append('|')
                .append(request.getPriority()).append('|').append(request.getCarrier());
        request.getItems().stream()
                .sorted(Comparator.comparing(i -> i.getSkuCode() == null ? String.valueOf(i.getSkuId()) : i.getSkuCode()))
                .forEach(i -> sb.append('|').append(i.getSkuCode() == null ? i.getSkuId() : i.getSkuCode())
                        .append(':').append(i.getQty() == null ? "0" : i.getQty().stripTrailingZeros().toPlainString()));
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(sb.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "内容摘要计算失败：" + e.getMessage());
        }
    }
}
