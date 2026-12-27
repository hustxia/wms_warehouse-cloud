package com.wms_warehouse.pda.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.pda.entity.WmsLabelTemplate;
import com.wms_warehouse.pda.mapper.WmsLabelTemplateMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/** V3.1 F-02：标签模板管理与渲染。 */
@RestController
@RequestMapping("/pda/label")
public class PdaLabelController {

    @Autowired
    private WmsLabelTemplateMapper templateMapper;

    @PostMapping("/templates/page")
    public Result<Map<String, Object>> page(@RequestBody Map<String, Object> body) {
        int pn = body.get("pageNum") == null ? 1 : Integer.parseInt(String.valueOf(body.get("pageNum")));
        int ps = body.get("pageSize") == null ? 20 : Integer.parseInt(String.valueOf(body.get("pageSize")));
        IPage<WmsLabelTemplate> page = templateMapper.selectPage(new Page<>(pn, ps),
                new LambdaQueryWrapper<WmsLabelTemplate>().orderByAsc(WmsLabelTemplate::getId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page.getRecords());
        out.put("total", page.getTotal());
        return Result.ok(out);
    }

    @PostMapping("/templates")
    public Result<Map<String, Object>> add(@RequestBody WmsLabelTemplate template) {
        template.setId(null);
        templateMapper.insert(template);
        return Result.ok(Map.of("id", String.valueOf(template.getId())));
    }

    @PutMapping("/templates")
    public Result<Map<String, Object>> update(@RequestBody WmsLabelTemplate template) {
        return Result.ok(Map.of("updated", templateMapper.updateById(template)));
    }

    @DeleteMapping("/templates/{id}")
    public Result<Map<String, Object>> delete(@PathVariable("id") Long id) {
        return Result.ok(Map.of("deleted", templateMapper.deleteById(id)));
    }

    @PostMapping("/render")
    public Result<Map<String, Object>> render(@RequestBody Map<String, Object> body) {
        String code = String.valueOf(body.get("templateCode"));
        WmsLabelTemplate tpl = templateMapper.selectOne(new LambdaQueryWrapper<WmsLabelTemplate>()
                .eq(WmsLabelTemplate::getTemplateCode, code)
                .eq(WmsLabelTemplate::getStatus, 1));
        if (tpl == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "标签模板不存在：" + code);
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> fields = body.get("fields") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        String html = tpl.getContent();
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            html = html.replace("${" + e.getKey() + "}", e.getValue() == null ? "" : String.valueOf(e.getValue()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("templateCode", code);
        out.put("widthMm", tpl.getWidthMm());
        out.put("heightMm", tpl.getHeightMm());
        out.put("html", html);
        out.put("fields", fields);
        return Result.ok(out);
    }
}
