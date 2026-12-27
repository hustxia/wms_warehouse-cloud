package com.wms_warehouse.pda.controller;

import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.service.PdaOperationService;
import com.wms_warehouse.pda.service.PdaScanService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.Map;

/** V3.1 F-03、F-05~F-08：扫码防错与 PDA 作业入口。 */
@RestController
@RequestMapping("/pda")
public class PdaOperationController {

    @Autowired
    private PdaScanService scanService;

    @Autowired
    private PdaOperationService operationService;

    @PostMapping("/scan/verify")
    public Result<Map<String, Object>> verify(@RequestBody Map<String, Object> body) {
        return Result.ok(Map.of("passed", true, "matched", scanService.verify(
                str(body.get("action")),
                body.get("orderId") == null ? null : Long.valueOf(String.valueOf(body.get("orderId"))),
                body.get("taskId") == null ? null : Long.valueOf(String.valueOf(body.get("taskId"))),
                str(body.get("skuBarcode")), str(body.get("locationCode")), str(body.get("batchNo")),
                body.get("qty") == null ? BigDecimal.ZERO : new BigDecimal(String.valueOf(body.get("qty"))))));
    }

    @PostMapping("/receive")
    public Result<Map<String, Object>> receive(@RequestBody Map<String, Object> body) {
        return Result.ok(operationService.receive(body));
    }

    @PostMapping("/putaway")
    public Result<Map<String, Object>> putaway(@RequestBody Map<String, Object> body) {
        return Result.ok(operationService.putaway(body));
    }

    @PostMapping("/pick")
    public Result<Map<String, Object>> pick(@RequestBody Map<String, Object> body) {
        return Result.ok(operationService.pick(body));
    }

    @PostMapping("/check")
    public Result<Map<String, Object>> check(@RequestBody Map<String, Object> body) {
        return Result.ok(operationService.check(body));
    }

    @PostMapping("/ship")
    public Result<Map<String, Object>> ship(@RequestBody Map<String, Object> body) {
        return Result.ok(operationService.ship(body));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }
}
