package com.wms_warehouse.pda.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.entity.WmsBarcodeRule;
import com.wms_warehouse.pda.mapper.WmsBarcodeRuleMapper;
import com.wms_warehouse.pda.service.BarcodeService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** V3.1 F-01：条码规则管理与生成/解析。 */
@RestController
@RequestMapping("/pda/barcode")
public class PdaBarcodeController {

    @Autowired
    private WmsBarcodeRuleMapper ruleMapper;

    @Autowired
    private BarcodeService barcodeService;

    @PostMapping("/rules/page")
    public Result<Map<String, Object>> page(@RequestBody Map<String, Object> body) {
        int pn = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int ps = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        String docType = body.get("docType") == null ? null : String.valueOf(body.get("docType"));
        IPage<WmsBarcodeRule> page = ruleMapper.selectPage(new Page<>(pn, ps),
                new LambdaQueryWrapper<WmsBarcodeRule>()
                        .eq(docType != null && !docType.isBlank(), WmsBarcodeRule::getDocType, docType)
                        .orderByAsc(WmsBarcodeRule::getId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page.getRecords());
        out.put("total", page.getTotal());
        return Result.ok(out);
    }

    @PostMapping("/rules")
    public Result<Map<String, Object>> add(@RequestBody WmsBarcodeRule rule) {
        rule.setId(null);
        rule.setCurrentSeq(0L);
        ruleMapper.insert(rule);
        return Result.ok(Map.of("id", String.valueOf(rule.getId())));
    }

    @PutMapping("/rules")
    public Result<Map<String, Object>> update(@RequestBody WmsBarcodeRule rule) {
        return Result.ok(Map.of("updated", ruleMapper.updateById(rule)));
    }

    @DeleteMapping("/rules/{id}")
    public Result<Map<String, Object>> delete(@PathVariable("id") Long id) {
        return Result.ok(Map.of("deleted", ruleMapper.deleteById(id)));
    }

    @PostMapping("/generate")
    public Result<Map<String, Object>> generate(@RequestBody Map<String, Object> body) {
        return Result.ok(barcodeService.generate(String.valueOf(body.get("ruleCode"))));
    }

    @PostMapping("/parse")
    public Result<Map<String, Object>> parse(@RequestBody Map<String, Object> body) {
        return Result.ok(barcodeService.parse(String.valueOf(body.get("barcode"))));
    }
}
