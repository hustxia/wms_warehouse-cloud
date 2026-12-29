package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.common.util.QtyUtils;
import com.wms_warehouse.entity.WmsImportBatch;
import com.wms_warehouse.entity.WmsImportRowResult;
import com.wms_warehouse.entity.WmsLocation;
import com.wms_warehouse.entity.WmsOwner;
import com.wms_warehouse.entity.WmsSku;
import com.wms_warehouse.entity.WmsWarehouse;
import com.wms_warehouse.entity.WmsZone;
import com.wms_warehouse.mapper.WmsImportBatchMapper;
import com.wms_warehouse.mapper.WmsImportRowResultMapper;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * V3.3 F-04 主数据 Excel 导入。
 *
 * <p>三条设计取舍：
 * <ol>
 *   <li><b>模板由服务端生成</b>：列顺序与解析顺序同源，前端不用维护一份可能过期的表头。</li>
 *   <li><b>试运行与提交共用同一套校验</b>：`preview` 不写库，但结论必须和 `commit` 一致，
 *       否则「试运行说没问题、提交却失败」比不给试运行更糟。</li>
 *   <li><b>文件 MD5 + 类型做幂等键</b>：同一份文件提交两次回放首次批次，主数据行数不变。</li>
 * </ol>
 */
@Slf4j
@Service
public class MasterImportService {

    /** 单文件行数上限：超过就该拆文件或走接口，而不是让一次请求跑几分钟 */
    private static final int MAX_ROWS = 2000;

    private static final Map<String, String[]> HEADERS = new LinkedHashMap<>();
    private static final Map<String, String[]> SAMPLES = new LinkedHashMap<>();

    static {
        HEADERS.put("WAREHOUSE", new String[]{"仓库编码", "仓库名称", "地址", "联系人", "联系电话", "状态"});
        SAMPLES.put("WAREHOUSE", new String[]{"WH-IMPORT-01", "导入仓示例", "上海市浦东新区示例路 1 号", "张三", "13800000000", "1"});
        HEADERS.put("ZONE", new String[]{"仓库编码", "库区编码", "库区名称", "库区类型", "状态"});
        SAMPLES.put("ZONE", new String[]{"WH-IMPORT-01", "ZN-IMPORT-01", "导入库区示例", "STORAGE", "1"});
        HEADERS.put("LOCATION", new String[]{"仓库编码", "库区编码", "库位编码", "库位类型", "排", "列", "层", "最大容量", "是否混放", "状态"});
        SAMPLES.put("LOCATION", new String[]{"WH-IMPORT-01", "ZN-IMPORT-01", "LC-IMPORT-01", "STORAGE", "1", "1", "1", "100", "1", "1"});
        HEADERS.put("SKU", new String[]{"SKU编码", "商品名称", "条码", "规格", "单位", "重量", "体积", "保质期(天)", "是否批次", "是否序列号", "状态"});
        SAMPLES.put("SKU", new String[]{"SKU-IMPORT-01", "导入商品示例", "6900000000001", "500ml", "瓶", "0.5", "0.001", "365", "1", "0", "1"});
        HEADERS.put("OWNER", new String[]{"货主编码", "货主名称", "联系人", "联系电话", "状态"});
        SAMPLES.put("OWNER", new String[]{"OW-IMPORT-01", "导入货主示例", "李四", "13900000000", "1"});
    }

    @Autowired
    private WmsWarehouseService warehouseService;

    @Autowired
    private WmsZoneService zoneService;

    @Autowired
    private WmsLocationService locationService;

    @Autowired
    private WmsSkuService skuService;

    @Autowired
    private WmsOwnerService ownerService;

    @Autowired
    private WmsImportBatchMapper batchMapper;

    @Autowired
    private WmsImportRowResultMapper rowMapper;

    /** 生成模板：表头 + 一行示例 + 填写说明 */
    public byte[] template(String masterType) {
        String type = requireType(masterType);
        String[] headers = HEADERS.get(type);
        String[] sample = SAMPLES.get(type);
        try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = wb.createSheet("数据");
            Row headerRow = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                headerRow.createCell(i).setCellValue(headers[i]);
                sheet.setColumnWidth(i, 18 * 256);
            }
            Row sampleRow = sheet.createRow(1);
            for (int i = 0; i < sample.length; i++) {
                sampleRow.createCell(i).setCellValue(sample[i]);
            }
            Sheet tips = wb.createSheet("填写说明");
            String[] notes = new String[]{
                    "1. 只解析第一个 Sheet（名为「数据」），表头必须与本模板完全一致。",
                    "2. 单文件最多 " + MAX_ROWS + " 行，示例行可直接改写或删除。",
                    "3. 编码列必填且同一次文件内不可重复；已存在的编码按更新处理。",
                    "4. 状态列填 1 启用 / 0 停用，留空默认 1。",
                    "5. 同一文件重复提交会回放首次导入批次，不会重复写入主数据。"
            };
            for (int i = 0; i < notes.length; i++) {
                tips.createRow(i).createCell(0).setCellValue(notes[i]);
            }
            tips.setColumnWidth(0, 80 * 256);
            wb.write(out);
            return out.toByteArray();
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "模板生成失败：" + e.getMessage());
        }
    }

    /** 试运行：解析 + 校验 + 预判新增/更新，不写任何表 */
    public Map<String, Object> preview(String masterType, MultipartFile file) {
        String type = requireType(masterType);
        List<Map<String, String>> rows = parse(type, readBytes(file));
        List<RowOutcome> outcomes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int rowNo = 2;
        for (Map<String, String> row : rows) {
            outcomes.add(checkUnique(type, row, rowNo++, seen));
        }
        Map<String, Object> out = summarize(outcomes);
        out.put("preview", true);
        out.put("masterType", type);
        out.put("rows", toRowMaps(outcomes));
        return out;
    }

    /** 提交：MD5 幂等 → 逐行 upsert → 批次与行结果落库 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> commit(String masterType, MultipartFile file) {
        String type = requireType(masterType);
        byte[] bytes = readBytes(file);
        String md5 = md5(bytes);
        WmsImportBatch existing = batchMapper.selectOne(new LambdaQueryWrapper<WmsImportBatch>()
                .eq(WmsImportBatch::getFileMd5, md5)
                .eq(WmsImportBatch::getMasterType, type)
                .last("LIMIT 1"));
        if (existing != null) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("batchNo", existing.getBatchNo());
            out.put("masterType", type);
            out.put("totalRows", existing.getTotalRows());
            out.put("inserted", existing.getInsertedRows());
            out.put("updated", existing.getUpdatedRows());
            out.put("skipped", existing.getSkippedRows());
            out.put("failed", existing.getFailedRows());
            out.put("status", existing.getStatus());
            out.put("duplicated", true);
            out.put("rows", toRowMaps(loadRows(existing.getId())));
            return out;
        }
        List<Map<String, String>> rows = parse(type, bytes);
        WmsImportBatch batch = new WmsImportBatch();
        batch.setBatchNo(QtyUtils.nextNo("IMP"));
        batch.setMasterType(type);
        batch.setFileName(file.getOriginalFilename());
        batch.setFileMd5(md5);
        batch.setTotalRows(rows.size());
        batch.setInsertedRows(0);
        batch.setUpdatedRows(0);
        batch.setSkippedRows(0);
        batch.setFailedRows(0);
        batch.setStatus("RUNNING");
        batch.setOperator("admin");
        batch.setStartedAt(LocalDateTime.now());
        batchMapper.insert(batch);

        List<RowOutcome> outcomes = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int rowNo = 2;
        int inserted = 0;
        int updated = 0;
        int failed = 0;
        for (Map<String, String> row : rows) {
            RowOutcome outcome = seenKey(type, row, rowNo, seen) ? duplicate(type, row, rowNo) : apply(type, row, rowNo);
            rowNo++;
            outcomes.add(outcome);
            if ("CREATED".equals(outcome.action)) {
                inserted++;
            } else if ("UPDATED".equals(outcome.action)) {
                updated++;
            } else if ("FAILED".equals(outcome.action)) {
                failed++;
            }
            WmsImportRowResult result = new WmsImportRowResult();
            result.setBatchId(batch.getId());
            result.setBatchNo(batch.getBatchNo());
            result.setRowNo(outcome.rowNo);
            result.setRowKey(outcome.key);
            result.setAction(outcome.action);
            result.setMessage(outcome.message);
            rowMapper.insert(result);
        }
        WmsImportBatch patch = new WmsImportBatch();
        patch.setId(batch.getId());
        patch.setInsertedRows(inserted);
        patch.setUpdatedRows(updated);
        patch.setSkippedRows(rows.size() - inserted - updated - failed);
        patch.setFailedRows(failed);
        patch.setFinishedAt(LocalDateTime.now());
        if (failed == 0) {
            patch.setStatus("SUCCESS");
        } else if (inserted + updated > 0) {
            patch.setStatus("PARTIAL");
        } else {
            patch.setStatus("FAILED");
        }
        batchMapper.updateById(patch);

        Map<String, Object> out = summarize(outcomes);
        out.put("batchNo", batch.getBatchNo());
        out.put("masterType", type);
        out.put("status", patch.getStatus());
        out.put("duplicated", false);
        out.put("rows", toRowMaps(outcomes));
        return out;
    }

    public Map<String, Object> page(Integer pageNum, Integer pageSize, String masterType) {
        Page<WmsImportBatch> page = batchMapper.selectPage(
                new Page<>(pageNum == null ? 1 : pageNum, pageSize == null ? 10 : pageSize),
                new LambdaQueryWrapper<WmsImportBatch>()
                        .eq(StringUtils.hasText(masterType), WmsImportBatch::getMasterType, masterType)
                        .orderByDesc(WmsImportBatch::getId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page.getRecords());
        out.put("total", page.getTotal());
        return out;
    }

    public Map<String, Object> detail(String batchNo) {
        WmsImportBatch batch = batchMapper.selectOne(new LambdaQueryWrapper<WmsImportBatch>()
                .eq(WmsImportBatch::getBatchNo, batchNo).last("LIMIT 1"));
        if (batch == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "导入批次不存在：" + batchNo);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("batch", batch);
        out.put("rows", toRowMaps(loadRows(batch.getId())));
        return out;
    }

    // ================= 校验与写入 =================

    /**
     * V3.3：同一次文件内业务键重复时，后者直接 FAILED。
     * 不这么挡的话，两行同编码在 upsert 里会互相覆盖，批次汇总「新增 2」实际只落 1 条。
     */
    private RowOutcome checkUnique(String type, Map<String, String> row, int rowNo, Set<String> seen) {
        if (seenKey(type, row, rowNo, seen)) {
            return duplicate(type, row, rowNo);
        }
        return check(type, row, rowNo);
    }

    /** 业务键首次出现返回 false 并登记；重复（或键为空，交给必填校验报错）返回 true */
    private static boolean seenKey(String type, Map<String, String> row, int rowNo, Set<String> seen) {
        String key = keyOf(type, row);
        if (!StringUtils.hasText(key)) {
            return false;
        }
        return !seen.add(key);
    }

    private RowOutcome duplicate(String type, Map<String, String> row, int rowNo) {
        String key = keyOf(type, row);
        return RowOutcome.failed(rowNo, key, "「" + keyHeader(type) + "」在文件内重复：" + key);
    }

    private static String keyHeader(String type) {
        switch (type) {
            case "WAREHOUSE":
                return "仓库编码";
            case "ZONE":
                return "库区编码";
            case "LOCATION":
                return "库位编码";
            case "SKU":
                return "SKU编码";
            case "OWNER":
                return "货主编码";
            default:
                return "编码";
        }
    }

    private RowOutcome check(String type, Map<String, String> row, int rowNo) {
        try {
            return validate(type, row, rowNo);
        } catch (BusinessException e) {
            return RowOutcome.failed(rowNo, keyOf(type, row), e.getMessage());
        }
    }

    private RowOutcome apply(String type, Map<String, String> row, int rowNo) {
        try {
            switch (type) {
                case "WAREHOUSE":
                    return applyWarehouse(row, rowNo);
                case "ZONE":
                    return applyZone(row, rowNo);
                case "LOCATION":
                    return applyLocation(row, rowNo);
                case "SKU":
                    return applySku(row, rowNo);
                case "OWNER":
                    return applyOwner(row, rowNo);
                default:
                    throw new BusinessException(BizCode.BIZ_FAIL, "不支持的主数据类型：" + type);
            }
        } catch (BusinessException e) {
            return RowOutcome.failed(rowNo, keyOf(type, row), e.getMessage());
        }
    }

    /** 只读校验：与 apply 的必填/引用规则一致，但只判新增还是更新，不写库 */
    private RowOutcome validate(String type, Map<String, String> row, int rowNo) {
        switch (type) {
            case "WAREHOUSE": {
                String code = require(row, "仓库编码");
                require(row, "仓库名称");
                status(row);
                boolean exists = warehouseService.count(new LambdaQueryWrapper<WmsWarehouse>()
                        .eq(WmsWarehouse::getWarehouseCode, code)) > 0;
                return RowOutcome.of(rowNo, code, exists ? "UPDATED" : "CREATED", exists ? "已存在，将更新" : "将新增");
            }
            case "ZONE": {
                String whCode = require(row, "仓库编码");
                String code = require(row, "库区编码");
                require(row, "库区名称");
                status(row);
                requireWarehouse(whCode);
                boolean exists = zoneService.count(new LambdaQueryWrapper<WmsZone>()
                        .eq(WmsZone::getZoneCode, code)) > 0;
                return RowOutcome.of(rowNo, code, exists ? "UPDATED" : "CREATED", exists ? "已存在，将更新" : "将新增");
            }
            case "LOCATION": {
                String whCode = require(row, "仓库编码");
                String zoneCode = require(row, "库区编码");
                String code = require(row, "库位编码");
                requireWarehouse(whCode);
                requireZone(zoneCode);
                parseDecimal(row, "最大容量");
                parseInteger(row, "排");
                parseInteger(row, "列");
                parseInteger(row, "层");
                flag(row, "是否混放", 1);
                status(row);
                boolean exists = locationService.count(new LambdaQueryWrapper<WmsLocation>()
                        .eq(WmsLocation::getLocationCode, code)) > 0;
                return RowOutcome.of(rowNo, code, exists ? "UPDATED" : "CREATED", exists ? "已存在，将更新" : "将新增");
            }
            case "SKU": {
                String code = require(row, "SKU编码");
                require(row, "商品名称");
                parseDecimal(row, "重量");
                parseDecimal(row, "体积");
                parseInteger(row, "保质期(天)");
                flag(row, "是否批次", 0);
                flag(row, "是否序列号", 0);
                status(row);
                boolean exists = skuService.count(new LambdaQueryWrapper<WmsSku>()
                        .eq(WmsSku::getSkuCode, code)) > 0;
                return RowOutcome.of(rowNo, code, exists ? "UPDATED" : "CREATED", exists ? "已存在，将更新" : "将新增");
            }
            case "OWNER": {
                String code = require(row, "货主编码");
                require(row, "货主名称");
                status(row);
                boolean exists = ownerService.count(new LambdaQueryWrapper<WmsOwner>()
                        .eq(WmsOwner::getOwnerCode, code)) > 0;
                return RowOutcome.of(rowNo, code, exists ? "UPDATED" : "CREATED", exists ? "已存在，将更新" : "将新增");
            }
            default:
                throw new BusinessException(BizCode.BIZ_FAIL, "不支持的主数据类型：" + type);
        }
    }

    private RowOutcome applyWarehouse(Map<String, String> row, int rowNo) {
        String code = require(row, "仓库编码");
        String name = require(row, "仓库名称");
        WmsWarehouse existing = warehouseService.getOne(new LambdaQueryWrapper<WmsWarehouse>()
                .eq(WmsWarehouse::getWarehouseCode, code).last("LIMIT 1"));
        WmsWarehouse entity = existing == null ? new WmsWarehouse() : existing;
        entity.setWarehouseCode(code);
        entity.setWarehouseName(name);
        entity.setAddress(text(row, "地址"));
        entity.setContactPerson(text(row, "联系人"));
        entity.setContactPhone(text(row, "联系电话"));
        entity.setStatus(status(row));
        if (existing == null) {
            entity.setCreatedAt(LocalDateTime.now());
            entity.setUpdatedAt(LocalDateTime.now());
            warehouseService.save(entity);
            return RowOutcome.of(rowNo, code, "CREATED", "新增仓库");
        }
        entity.setUpdatedAt(LocalDateTime.now());
        warehouseService.updateById(entity);
        return RowOutcome.of(rowNo, code, "UPDATED", "更新仓库");
    }

    private RowOutcome applyZone(Map<String, String> row, int rowNo) {
        String whCode = require(row, "仓库编码");
        String code = require(row, "库区编码");
        String name = require(row, "库区名称");
        WmsWarehouse warehouse = requireWarehouse(whCode);
        WmsZone existing = zoneService.getOne(new LambdaQueryWrapper<WmsZone>()
                .eq(WmsZone::getZoneCode, code).last("LIMIT 1"));
        WmsZone entity = existing == null ? new WmsZone() : existing;
        entity.setWarehouseId(warehouse.getId());
        entity.setZoneCode(code);
        entity.setZoneName(name);
        entity.setZoneType(defaultIfBlank(text(row, "库区类型"), "STORAGE"));
        entity.setStatus(status(row));
        if (existing == null) {
            entity.setCreatedAt(LocalDateTime.now());
            zoneService.save(entity);
            return RowOutcome.of(rowNo, code, "CREATED", "新增库区");
        }
        zoneService.updateById(entity);
        return RowOutcome.of(rowNo, code, "UPDATED", "更新库区");
    }

    private RowOutcome applyLocation(Map<String, String> row, int rowNo) {
        String whCode = require(row, "仓库编码");
        String zoneCode = require(row, "库区编码");
        String code = require(row, "库位编码");
        WmsWarehouse warehouse = requireWarehouse(whCode);
        WmsZone zone = requireZone(zoneCode);
        WmsLocation existing = locationService.getOne(new LambdaQueryWrapper<WmsLocation>()
                .eq(WmsLocation::getLocationCode, code).last("LIMIT 1"));
        WmsLocation entity = existing == null ? new WmsLocation() : existing;
        entity.setWarehouseId(warehouse.getId());
        entity.setZoneId(zone.getId());
        entity.setLocationCode(code);
        entity.setLocationType(defaultIfBlank(text(row, "库位类型"), "STORAGE"));
        entity.setRowNo(parseInteger(row, "排"));
        entity.setColNo(parseInteger(row, "列"));
        entity.setLayerNo(parseInteger(row, "层"));
        entity.setMaxCapacity(parseDecimal(row, "最大容量"));
        entity.setIsMixed(flag(row, "是否混放", 1));
        entity.setStatus(status(row));
        if (existing == null) {
            entity.setCreatedAt(LocalDateTime.now());
            locationService.save(entity);
            return RowOutcome.of(rowNo, code, "CREATED", "新增库位");
        }
        locationService.updateById(entity);
        return RowOutcome.of(rowNo, code, "UPDATED", "更新库位");
    }

    private RowOutcome applySku(Map<String, String> row, int rowNo) {
        String code = require(row, "SKU编码");
        String name = require(row, "商品名称");
        WmsSku existing = skuService.getOne(new LambdaQueryWrapper<WmsSku>()
                .eq(WmsSku::getSkuCode, code).last("LIMIT 1"));
        WmsSku entity = existing == null ? new WmsSku() : existing;
        entity.setSkuCode(code);
        entity.setSkuName(name);
        entity.setBarcode(text(row, "条码"));
        entity.setSpec(text(row, "规格"));
        entity.setUnit(defaultIfBlank(text(row, "单位"), "件"));
        entity.setWeight(parseDecimal(row, "重量"));
        entity.setVolume(parseDecimal(row, "体积"));
        entity.setShelfLife(parseInteger(row, "保质期(天)"));
        entity.setIsBatch(flag(row, "是否批次", 0));
        entity.setIsSerial(flag(row, "是否序列号", 0));
        entity.setStatus(status(row));
        if (existing == null) {
            entity.setCreatedAt(LocalDateTime.now());
            skuService.save(entity);
            return RowOutcome.of(rowNo, code, "CREATED", "新增SKU");
        }
        skuService.updateById(entity);
        return RowOutcome.of(rowNo, code, "UPDATED", "更新SKU");
    }

    private RowOutcome applyOwner(Map<String, String> row, int rowNo) {
        String code = require(row, "货主编码");
        String name = require(row, "货主名称");
        WmsOwner existing = ownerService.getOne(new LambdaQueryWrapper<WmsOwner>()
                .eq(WmsOwner::getOwnerCode, code).last("LIMIT 1"));
        WmsOwner entity = existing == null ? new WmsOwner() : existing;
        entity.setOwnerCode(code);
        entity.setOwnerName(name);
        entity.setContact(text(row, "联系人"));
        entity.setPhone(text(row, "联系电话"));
        entity.setStatus(status(row));
        if (existing == null) {
            entity.setCreatedAt(LocalDateTime.now());
            ownerService.save(entity);
            return RowOutcome.of(rowNo, code, "CREATED", "新增货主");
        }
        ownerService.updateById(entity);
        return RowOutcome.of(rowNo, code, "UPDATED", "更新货主");
    }

    // ================= 解析与工具 =================

    private List<Map<String, String>> parse(String type, byte[] bytes) {
        String[] headers = HEADERS.get(type);
        try (Workbook wb = WorkbookFactory.create(new java.io.ByteArrayInputStream(bytes))) {
            Sheet sheet = wb.getSheetAt(0);
            if (sheet == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "Excel 中没有可解析的 Sheet");
            }
            Row headerRow = sheet.getRow(0);
            if (headerRow == null) {
                throw new BusinessException(BizCode.BIZ_FAIL, "Excel 第一行必须是表头");
            }
            for (int i = 0; i < headers.length; i++) {
                String actual = cellText(headerRow.getCell(i));
                if (!headers[i].equals(actual)) {
                    throw new BusinessException(BizCode.BIZ_FAIL,
                            "表头不匹配：第 " + (i + 1) + " 列应为「" + headers[i] + "」，实际为「" + actual + "」");
                }
            }
            List<Map<String, String>> rows = new ArrayList<>();
            for (int r = 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                Map<String, String> data = new LinkedHashMap<>();
                boolean empty = true;
                for (int c = 0; c < headers.length; c++) {
                    String value = cellText(row.getCell(c));
                    data.put(headers[c], value);
                    if (StringUtils.hasText(value)) {
                        empty = false;
                    }
                }
                if (!empty) {
                    rows.add(data);
                }
            }
            if (rows.isEmpty()) {
                throw new BusinessException(BizCode.BIZ_FAIL, "Excel 没有数据行");
            }
            if (rows.size() > MAX_ROWS) {
                throw new BusinessException(BizCode.BIZ_FAIL,
                        "单文件最多 " + MAX_ROWS + " 行，当前 " + rows.size() + " 行，请拆分后再导入");
            }
            return rows;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "Excel 解析失败：" + e.getMessage());
        }
    }

    private static String cellText(Cell cell) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC) {
            double d = cell.getNumericCellValue();
            if (d == Math.floor(d) && !Double.isInfinite(d)) {
                return String.valueOf((long) d);
            }
            return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
        }
        return new DataFormatter().formatCellValue(cell).trim();
    }

    private static String require(Map<String, String> row, String header) {
        String v = text(row, header);
        if (!StringUtils.hasText(v)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "「" + header + "」不能为空");
        }
        return v;
    }

    private static String text(Map<String, String> row, String header) {
        String v = row.get(header);
        return v == null ? "" : v.trim();
    }

    private static String defaultIfBlank(String v, String def) {
        return StringUtils.hasText(v) ? v : def;
    }

    private static Integer status(Map<String, String> row) {
        String v = text(row, "状态");
        if (!StringUtils.hasText(v)) {
            return 1;
        }
        if ("启用".equals(v) || "正常".equals(v) || "可用".equals(v)) {
            return 1;
        }
        if ("停用".equals(v) || "锁定".equals(v)) {
            return 0;
        }
        try {
            int i = Integer.parseInt(v);
            if (i != 0 && i != 1) {
                throw new NumberFormatException();
            }
            return i;
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "「状态」只能填 1 启用 / 0 停用，实际为「" + v + "」");
        }
    }

    private static Integer flag(Map<String, String> row, String header, int def) {
        String v = text(row, header);
        if (!StringUtils.hasText(v)) {
            return def;
        }
        if ("是".equals(v) || "Y".equalsIgnoreCase(v) || "true".equalsIgnoreCase(v)) {
            return 1;
        }
        if ("否".equals(v) || "N".equalsIgnoreCase(v) || "false".equalsIgnoreCase(v)) {
            return 0;
        }
        try {
            int i = Integer.parseInt(v);
            if (i != 0 && i != 1) {
                throw new NumberFormatException();
            }
            return i;
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "「" + header + "」只能填 1 是 / 0 否，实际为「" + v + "」");
        }
    }

    private static BigDecimal parseDecimal(Map<String, String> row, String header) {
        String v = text(row, header);
        if (!StringUtils.hasText(v)) {
            return null;
        }
        try {
            BigDecimal d = new BigDecimal(v);
            if (d.signum() < 0) {
                throw new BusinessException(BizCode.BIZ_FAIL, "「" + header + "」不能为负数：" + v);
            }
            return d;
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "「" + header + "」必须是数字，实际为「" + v + "」");
        }
    }

    private static Integer parseInteger(Map<String, String> row, String header) {
        String v = text(row, header);
        if (!StringUtils.hasText(v)) {
            return null;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "「" + header + "」必须是整数，实际为「" + v + "」");
        }
    }

    private WmsWarehouse requireWarehouse(String warehouseCode) {
        WmsWarehouse wh = warehouseService.getOne(new LambdaQueryWrapper<WmsWarehouse>()
                .eq(WmsWarehouse::getWarehouseCode, warehouseCode).last("LIMIT 1"));
        if (wh == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "仓库编码不存在：" + warehouseCode);
        }
        return wh;
    }

    private WmsZone requireZone(String zoneCode) {
        WmsZone zone = zoneService.getOne(new LambdaQueryWrapper<WmsZone>()
                .eq(WmsZone::getZoneCode, zoneCode).last("LIMIT 1"));
        if (zone == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "库区编码不存在：" + zoneCode);
        }
        return zone;
    }

    private static String keyOf(String type, Map<String, String> row) {
        switch (type) {
            case "WAREHOUSE":
                return text(row, "仓库编码");
            case "ZONE":
                return text(row, "库区编码");
            case "LOCATION":
                return text(row, "库位编码");
            case "SKU":
                return text(row, "SKU编码");
            case "OWNER":
                return text(row, "货主编码");
            default:
                return "";
        }
    }

    private static String requireType(String masterType) {
        String type = masterType == null ? "" : masterType.trim().toUpperCase();
        if (!HEADERS.containsKey(type)) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "不支持的主数据类型：" + masterType + "，可选 " + HEADERS.keySet());
        }
        return type;
    }

    private static byte[] readBytes(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "请选择要导入的 Excel 文件");
        }
        try {
            return file.getBytes();
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "文件读取失败：" + e.getMessage());
        }
    }

    private static String md5(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            return HexFormat.of().formatHex(md.digest(bytes));
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "文件摘要计算失败：" + e.getMessage());
        }
    }

    private List<WmsImportRowResult> loadRows(Long batchId) {
        return rowMapper.selectList(new LambdaQueryWrapper<WmsImportRowResult>()
                .eq(WmsImportRowResult::getBatchId, batchId)
                .orderByAsc(WmsImportRowResult::getRowNo));
    }

    private Map<String, Object> summarize(List<RowOutcome> outcomes) {
        int inserted = 0;
        int updated = 0;
        int failed = 0;
        for (RowOutcome o : outcomes) {
            if ("CREATED".equals(o.action)) {
                inserted++;
            } else if ("UPDATED".equals(o.action)) {
                updated++;
            } else if ("FAILED".equals(o.action)) {
                failed++;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("totalRows", outcomes.size());
        out.put("inserted", inserted);
        out.put("updated", updated);
        out.put("skipped", outcomes.size() - inserted - updated - failed);
        out.put("failed", failed);
        return out;
    }

    private List<Map<String, Object>> toRowMaps(List<?> rows) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object o : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            if (o instanceof RowOutcome r) {
                row.put("rowNo", r.rowNo);
                row.put("rowKey", r.key);
                row.put("action", r.action);
                row.put("message", r.message);
            } else if (o instanceof WmsImportRowResult r) {
                row.put("rowNo", r.getRowNo());
                row.put("rowKey", r.getRowKey());
                row.put("action", r.getAction());
                row.put("message", r.getMessage());
            }
            out.add(row);
        }
        return out;
    }

    /** 行级结果（试运行与提交共用，保证两条路径结论一致） */
    private static class RowOutcome {
        private final int rowNo;
        private final String key;
        private final String action;
        private final String message;

        private RowOutcome(int rowNo, String key, String action, String message) {
            this.rowNo = rowNo;
            this.key = key;
            this.action = action;
            this.message = message;
        }

        static RowOutcome of(int rowNo, String key, String action, String message) {
            return new RowOutcome(rowNo, key, action, message);
        }

        static RowOutcome failed(int rowNo, String key, String message) {
            return new RowOutcome(rowNo, key, "FAILED", message);
        }
    }
}
