package com.wms_warehouse.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.dto.biz.PutawayRequest;
import com.wms_warehouse.dto.biz.ReceiveRequest;
import com.wms_warehouse.service.WmsInboundBizService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * V3.1 PDA 内部入口：复用既有收货/上架业务实现，不制造第二条库存写入口。
 * 由 InternalAuthFilter 校验 V2.0 HMAC 签名；网关不路由 /internal/**。
 */
@RestController
@RequestMapping("/internal/pda")
public class InternalPdaController {

    @Autowired
    private WmsInboundBizService inboundBizService;

    @PostMapping("/receive")
    public Result<Map<String, Object>> receive(@RequestBody Map<String, Object> body) {
        ReceiveRequest req = new ReceiveRequest();
        req.setRequestId(str(body.get("requestId")));
        List<ReceiveRequest.Item> items = new ArrayList<>();
        for (Object element : list(body.get("items"))) {
            Map<?, ?> m = (Map<?, ?>) element;
            ReceiveRequest.Item item = new ReceiveRequest.Item();
            item.setItemId(num(m.get("itemId")));
            item.setReceivedQty(dec(m.get("receivedQty")));
            item.setBatchNo(str(m.get("batchNo")));
            item.setProductionDate(date(m.get("productionDate")));
            item.setExpiryDate(date(m.get("expiryDate")));
            items.add(item);
        }
        req.setItems(items);
        return Result.ok(inboundBizService.receive(num(body.get("orderId")), req));
    }

    @PostMapping("/putaway")
    public Result<Map<String, Object>> putaway(@RequestBody Map<String, Object> body) {
        PutawayRequest req = new PutawayRequest();
        req.setRequestId(str(body.get("requestId")));
        List<PutawayRequest.Item> items = new ArrayList<>();
        for (Object element : list(body.get("items"))) {
            Map<?, ?> m = (Map<?, ?>) element;
            PutawayRequest.Item item = new PutawayRequest.Item();
            item.setItemId(num(m.get("itemId")));
            item.setLocationId(num(m.get("locationId")));
            item.setPutawayQty(dec(m.get("putawayQty")));
            items.add(item);
        }
        req.setItems(items);
        return Result.ok(inboundBizService.putaway(num(body.get("orderId")), req));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long num(Object o) {
        return o == null ? null : Long.valueOf(String.valueOf(o));
    }

    private static BigDecimal dec(Object o) {
        return o == null ? null : new BigDecimal(String.valueOf(o));
    }

    private static LocalDate date(Object o) {
        return o == null || String.valueOf(o).isBlank() ? null : LocalDate.parse(String.valueOf(o));
    }

    @SuppressWarnings("unchecked")
    private static List<?> list(Object o) {
        return o == null ? List.of() : (List<?>) o;
    }
}
