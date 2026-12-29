package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.util.CsvExport;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.pda.client.PrintInboundClient;
import com.wms_warehouse.pda.client.PrintOutboundClient;
import com.wms_warehouse.pda.entity.WmsLabelTemplate;
import com.wms_warehouse.pda.entity.WmsPrintJob;
import com.wms_warehouse.pda.entity.WmsPrinter;
import com.wms_warehouse.pda.mapper.WmsLabelTemplateMapper;
import com.wms_warehouse.pda.mapper.WmsPrintJobMapper;
import com.wms_warehouse.pda.mapper.WmsPrinterMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.3 F-03 打印任务：服务端渲染 + 任务留痕。
 *
 * <p>渲染结果整段落库（{@code rendered_html}），而不是只存模板 + 单据引用：
 * 单据随后被改（比如改了承运商），历史打印记录仍要能还原「当时打出来的样子」。
 */
@Slf4j
@Service
public class PrintJobService {

    @Autowired
    private WmsPrintJobMapper jobMapper;

    @Autowired
    private WmsPrinterMapper printerMapper;

    @Autowired
    private WmsLabelTemplateMapper templateMapper;

    @Autowired
    private PrintOutboundClient printOutboundClient;

    @Autowired
    private PrintInboundClient printInboundClient;

    /** 渲染并建任务；同一 requestId 重复调用回放原任务 */
    public Map<String, Object> render(Map<String, Object> body) {
        String docType = str(body.get("docType"));
        String templateCode = str(body.get("templateCode"));
        String requestId = str(body.get("requestId"));
        if (!StringUtils.hasText(docType)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "docType 不能为空");
        }
        if (!StringUtils.hasText(templateCode)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "templateCode 不能为空");
        }
        if (!StringUtils.hasText(requestId)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "requestId 不能为空");
        }
        Long docId = longOf(body.get("docId"));
        if (docId == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "docId 不能为空");
        }
        WmsPrintJob existing = jobMapper.selectOne(new LambdaQueryWrapper<WmsPrintJob>()
                .eq(WmsPrintJob::getRequestId, requestId).last("LIMIT 1"));
        if (existing != null) {
            return jobResult(existing, true);
        }
        String type = docType.trim().toUpperCase();
        WmsLabelTemplate template = templateMapper.selectOne(new LambdaQueryWrapper<WmsLabelTemplate>()
                .eq(WmsLabelTemplate::getTemplateCode, templateCode)
                .eq(WmsLabelTemplate::getStatus, 1).last("LIMIT 1"));
        if (template == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "标签模板不存在或已停用：" + templateCode);
        }
        String printerCode = str(body.get("printerCode"));
        if (StringUtils.hasText(printerCode)) {
            WmsPrinter printer = printerMapper.selectOne(new LambdaQueryWrapper<WmsPrinter>()
                    .eq(WmsPrinter::getPrinterCode, printerCode).last("LIMIT 1"));
            if (printer == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "打印机不存在：" + printerCode);
            }
            if (printer.getStatus() == null || printer.getStatus() != 1) {
                throw new BusinessException(BizCode.BIZ_FAIL, "打印机已停用：" + printerCode);
            }
        } else {
            WmsPrinter defaultPrinter = printerMapper.selectOne(new LambdaQueryWrapper<WmsPrinter>()
                    .eq(WmsPrinter::getIsDefault, 1).eq(WmsPrinter::getStatus, 1)
                    .orderByAsc(WmsPrinter::getId).last("LIMIT 1"));
            printerCode = defaultPrinter == null ? null : defaultPrinter.getPrinterCode();
        }
        Map<String, Object> fields = loadFields(type, docId);
        String html = template.getContent();
        for (Map.Entry<String, Object> e : fields.entrySet()) {
            html = html.replace("${" + e.getKey() + "}", e.getValue() == null ? "" : String.valueOf(e.getValue()));
        }
        WmsPrintJob job = new WmsPrintJob();
        job.setJobNo(QtyUtils.nextNo("PJ"));
        job.setDocType(type);
        job.setDocId(docId);
        job.setDocNo(str(fields.get("orderNo")));
        job.setTemplateCode(templateCode);
        job.setPrinterCode(printerCode);
        job.setCopies(body.get("copies") == null ? 1 : Integer.parseInt(String.valueOf(body.get("copies"))));
        job.setRenderedHtml(html);
        job.setStatus("PENDING");
        job.setRequestId(requestId);
        try {
            jobMapper.insert(job);
        } catch (DuplicateKeyException e) {
            WmsPrintJob raced = jobMapper.selectOne(new LambdaQueryWrapper<WmsPrintJob>()
                    .eq(WmsPrintJob::getRequestId, requestId).last("LIMIT 1"));
            if (raced != null) {
                return jobResult(raced, true);
            }
            throw new BusinessException(BizCode.BIZ_FAIL, "打印任务创建冲突，请重试");
        }
        Map<String, Object> out = jobResult(job, false);
        out.put("html", html);
        out.put("widthMm", template.getWidthMm());
        out.put("heightMm", template.getHeightMm());
        return out;
    }

    /** 标记已打印：条件 UPDATE，重复标记返回业务错误而不是静默成功 */
    public Map<String, Object> printed(Long id, String operator) {
        boolean ok = jobMapper.update(null, new LambdaUpdateWrapper<WmsPrintJob>()
                .eq(WmsPrintJob::getId, id)
                .eq(WmsPrintJob::getStatus, "PENDING")
                .set(WmsPrintJob::getStatus, "PRINTED")
                .set(WmsPrintJob::getPrintedAt, LocalDateTime.now())
                .set(WmsPrintJob::getPrintedBy, operator)) > 0;
        if (!ok) {
            throw new BusinessException(BizCode.BIZ_FAIL, "任务不存在或已处理");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("status", "PRINTED");
        return out;
    }

    /** 标记失败（缺纸/离线等），保留原因便于复盘 */
    public Map<String, Object> failed(Long id, String reason) {
        boolean ok = jobMapper.update(null, new LambdaUpdateWrapper<WmsPrintJob>()
                .eq(WmsPrintJob::getId, id)
                .eq(WmsPrintJob::getStatus, "PENDING")
                .set(WmsPrintJob::getStatus, "FAILED")
                .set(WmsPrintJob::getFailReason, reason == null ? "打印失败" : reason)) > 0;
        if (!ok) {
            throw new BusinessException(BizCode.BIZ_FAIL, "任务不存在或已处理");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(id));
        out.put("status", "FAILED");
        return out;
    }

    public Map<String, Object> page(Integer pageNum, Integer pageSize, String docType, String status,
                                    String printerCode, String docNo) {
        Page<WmsPrintJob> page = jobMapper.selectPage(
                new Page<>(pageNum == null ? 1 : pageNum, pageSize == null ? 10 : pageSize),
                new LambdaQueryWrapper<WmsPrintJob>()
                        .eq(StringUtils.hasText(docType), WmsPrintJob::getDocType, docType)
                        .eq(StringUtils.hasText(status), WmsPrintJob::getStatus, status)
                        .eq(StringUtils.hasText(printerCode), WmsPrintJob::getPrinterCode, printerCode)
                        .like(StringUtils.hasText(docNo), WmsPrintJob::getDocNo, docNo)
                        .orderByDesc(WmsPrintJob::getId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page.getRecords());
        out.put("total", page.getTotal());
        return out;
    }

    public WmsPrintJob detail(Long id) {
        WmsPrintJob job = jobMapper.selectById(id);
        if (job == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "打印任务不存在");
        }
        return job;
    }

    /** 导出与分页共用同一查询条件，只是不分页 */
    public ResponseEntity<byte[]> export(String docType, String status, String printerCode, String docNo) {
        List<WmsPrintJob> jobs = jobMapper.selectList(new LambdaQueryWrapper<WmsPrintJob>()
                .eq(StringUtils.hasText(docType), WmsPrintJob::getDocType, docType)
                .eq(StringUtils.hasText(status), WmsPrintJob::getStatus, status)
                .eq(StringUtils.hasText(printerCode), WmsPrintJob::getPrinterCode, printerCode)
                .like(StringUtils.hasText(docNo), WmsPrintJob::getDocNo, docNo)
                .orderByDesc(WmsPrintJob::getId));
        List<Map<String, Object>> rows = new ArrayList<>();
        for (WmsPrintJob job : jobs) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("jobNo", job.getJobNo());
            row.put("docType", job.getDocType());
            row.put("docNo", job.getDocNo());
            row.put("templateCode", job.getTemplateCode());
            row.put("printerCode", job.getPrinterCode());
            row.put("copies", job.getCopies());
            row.put("status", job.getStatus());
            row.put("printedBy", job.getPrintedBy());
            row.put("printedAt", job.getPrintedAt());
            rows.add(row);
        }
        return CsvExport.response("打印任务.csv",
                List.of("任务号", "单据类型", "单据号", "模板", "打印机", "份数", "状态", "打印人", "打印时间"),
                List.of("jobNo", "docType", "docNo", "templateCode", "printerCode", "copies", "status", "printedBy", "printedAt"),
                rows);
    }

    private Map<String, Object> loadFields(String docType, Long docId) {
        Result<Map<String, Object>> result;
        if ("INBOUND".equals(docType)) {
            result = printInboundClient.printData(docType, docId);
        } else {
            result = printOutboundClient.printData(docType, docId);
        }
        if (result == null || result.getData() == null) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    result == null ? "打印取数无响应" : result.getMsg());
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> fields = (Map<String, Object>) result.getData().get("fields");
        if (fields == null) {
            fields = Map.of();
        }
        return fields;
    }

    private Map<String, Object> jobResult(WmsPrintJob job, boolean duplicated) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", String.valueOf(job.getId()));
        out.put("jobNo", job.getJobNo());
        out.put("docType", job.getDocType());
        out.put("docId", String.valueOf(job.getDocId()));
        out.put("docNo", job.getDocNo());
        out.put("templateCode", job.getTemplateCode());
        out.put("printerCode", job.getPrinterCode());
        out.put("copies", job.getCopies());
        out.put("status", job.getStatus());
        out.put("duplicated", duplicated);
        return out;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long longOf(Object o) {
        if (o == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(o));
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
