package com.wms_warehouse.controller;

import com.wms_warehouse.common.log.Log;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.service.MasterImportService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.OutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** V3.3 F-04 主数据 Excel 导入（模板/试运行/提交/批次）。 */
@RestController
public class MasterImportController {

    @Autowired
    private MasterImportService importService;

    @GetMapping("/wms_master_import/template")
    public void template(@RequestParam(value = "masterType", required = false) String masterType,
                         HttpServletResponse response) throws Exception {
        byte[] bytes = importService.template(masterType);
        String fileName = URLEncoder.encode("主数据导入模板-" + masterType + ".xlsx", StandardCharsets.UTF_8)
                .replace("+", "%20");
        response.setContentType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + fileName);
        response.setHeader("Content-Length", String.valueOf(bytes.length));
        try (OutputStream out = response.getOutputStream()) {
            out.write(bytes);
            out.flush();
        }
    }

    @PostMapping("/wms_master_import/preview")
    public Result<Map<String, Object>> preview(@RequestPart("file") MultipartFile file,
                                               @RequestParam(value = "masterType", required = false) String masterType) {
        return Result.ok(importService.preview(masterType, file));
    }

    @Log(title = "主数据导入", type = "IMPORT")
    @PostMapping("/wms_master_import/commit")
    public Result<Map<String, Object>> commit(@RequestPart("file") MultipartFile file,
                                              @RequestParam(value = "masterType", required = false) String masterType) {
        return Result.ok(importService.commit(masterType, file));
    }

    @PostMapping("/wms_master_import/page")
    public Result<Map<String, Object>> page(@RequestBody Map<String, Object> body) {
        return Result.ok(importService.page(num(body.get("pageNum")), num(body.get("pageSize")),
                str(body.get("masterType"))));
    }

    @GetMapping("/wms_master_import/{batchNo}")
    public Result<Map<String, Object>> detail(@PathVariable("batchNo") String batchNo) {
        return Result.ok(importService.detail(batchNo));
    }

    private static Integer num(Object o) {
        return o == null ? null : Integer.valueOf(String.valueOf(o));
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }
}
