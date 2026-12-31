package com.wms_warehouse.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.dto.WmsInventoryLockPageDTO;
import com.wms_warehouse.dto.WmsInventoryLockSaveDTO;
import com.wms_warehouse.service.WmsInventoryLockService;
import com.wms_warehouse.entity.WmsInventoryLock;
import com.wms_warehouse.vo.WmsInventoryLockVO;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.ref.RefNameResolver;
import com.wms_warehouse.common.log.Log;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.ArrayList;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.multipart.MultipartFile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 库存锁定表 Controller
 */
@Tag(name = "库存锁定表管理", description = "库存锁定表管理")
@RestController
@RequestMapping("/wms_inventory_lock")
public class WmsInventoryLockController {

    // Service 注入无条件保留（理由见 import 区注释）
    @Autowired
    private WmsInventoryLockService wmsInventoryLockService;

    @Autowired
    private RefNameResolver refNameResolver;
    @Autowired
    private com.wms_warehouse.common.util.DictTexts dictTexts;
    // <gen:begin key="controller-body">

@Operation(summary = "分页查询库存锁定表")
@PostMapping("/page")
public Result<Page<WmsInventoryLockVO>> page(@RequestBody WmsInventoryLockPageDTO dto) {
    Page<WmsInventoryLock> page = new Page<>(dto.getPageNum(), dto.getPageSize());
    LambdaQueryWrapper<WmsInventoryLock> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByDesc(WmsInventoryLock::getId);
    wmsInventoryLockService.page(page, wrapper);
    Page<WmsInventoryLockVO> voPage = new Page<>();
    BeanUtils.copyProperties(page, voPage);
    List<WmsInventoryLockVO> records = page.getRecords().stream()
            .map(e -> {
                WmsInventoryLockVO vo = new WmsInventoryLockVO();
                BeanUtils.copyProperties(e, vo);
                return vo;
            })
            .toList();
    voPage.setRecords(records);
    fillRefNames(records);
    return Result.ok(voPage);
}

@Operation(summary = "导出库存锁定表 Excel（按查询条件过滤；不传条件导出全部）")
@PostMapping("/export")
public ResponseEntity<byte[]> export(@RequestBody(required = false) WmsInventoryLockPageDTO query) throws IOException {
    // 复用列表页的筛选口径：导出的行必须和用户在页面上看到的一致，
    // 否则「筛出 20 条、导出 2000 条」会被当成 bug。
    LambdaQueryWrapper<WmsInventoryLock> wrapper = new LambdaQueryWrapper<>();
    if (query != null) {
    }
    wrapper.orderByDesc(WmsInventoryLock::getId);
    List<WmsInventoryLock> rows = wmsInventoryLockService.list(wrapper);
    try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
        Sheet sheet = wb.createSheet("库存锁定表");
        Row header = sheet.createRow(0);
        header.createCell(0).setCellValue("锁定流水号");
        header.createCell(1).setCellValue("库存");
        header.createCell(2).setCellValue("SKU ID");
        header.createCell(3).setCellValue("库位");
        header.createCell(4).setCellValue("锁定数量");
        header.createCell(5).setCellValue("关联订单号");
        header.createCell(6).setCellValue("锁定类型");
        header.createCell(7).setCellValue("状态");
        header.createCell(8).setCellValue("创建时间");
        header.createCell(9).setCellValue("释放时间");
        int rowIndex = 1;
        for (WmsInventoryLock e : rows) {
            Row row = sheet.createRow(rowIndex++);
            row.createCell(0).setCellValue(cellText(e.getLockNo()));
            row.createCell(1).setCellValue(cellNum(e.getInventoryId()));
            row.createCell(2).setCellValue(cellNum(e.getSkuId()));
            row.createCell(3).setCellValue(cellNum(e.getLocationId()));
            row.createCell(4).setCellValue(cellNum(e.getLockedQty()));
            row.createCell(5).setCellValue(cellText(e.getRefOrderNo()));
            row.createCell(6).setCellValue(cellText(e.getLockType()));
            row.createCell(7).setCellValue(cellNum(e.getStatus()));
            row.createCell(8).setCellValue(cellText(e.getCreatedAt()));
            row.createCell(9).setCellValue(cellText(e.getReleasedAt()));
        }
        wb.write(bos);
        String fileName = URLEncoder.encode("库存锁定表.xlsx", StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + fileName)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(bos.toByteArray());
    }
}

@Operation(summary = "根据ID查询库存锁定表")
@GetMapping("/{id}")
public Result<WmsInventoryLockVO> getById(@PathVariable("id") Long id) {
    WmsInventoryLock entity = wmsInventoryLockService.getById(id);
    if (entity == null) {
        return Result.ok(null);
    }
    WmsInventoryLockVO vo = new WmsInventoryLockVO();
    BeanUtils.copyProperties(entity, vo);
    fillRefNames(List.of(vo));
    return Result.ok(vo);
}

@Operation(summary = "新增库存锁定表")
@Log(title = "库存锁定表", type = "INSERT")
@PostMapping
public Result<Void> add(@Valid @RequestBody WmsInventoryLockSaveDTO dto) {
    WmsInventoryLock entity = new WmsInventoryLock();
    BeanUtils.copyProperties(dto, entity);
    wmsInventoryLockService.save(entity);
    return Result.ok();
}

@Operation(summary = "修改库存锁定表")
@Log(title = "库存锁定表", type = "UPDATE")
@PutMapping
public Result<Void> update(@Valid @RequestBody WmsInventoryLockSaveDTO dto) {
    WmsInventoryLock entity = new WmsInventoryLock();
    BeanUtils.copyProperties(dto, entity);
    wmsInventoryLockService.updateById(entity);
    return Result.ok();
}

@Operation(summary = "删除库存锁定表")
@Log(title = "库存锁定表", type = "DELETE")
@DeleteMapping("/{id}")
public Result<Void> delete(@PathVariable("id") Long id) {
    wmsInventoryLockService.removeById(id);
    return Result.ok();
}
    // <gen:end key="controller-body">

    private static String cellText(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    private static double cellNum(Object value) {
        return value instanceof Number number ? number.doubleValue() : 0D;
    }

    private static String text(Row row, Integer col) {
        if (col == null || row == null) {
            return null;
        }
        String value = cellText(row.getCell(col)).trim();
        return value.isEmpty() ? null : value;
    }
    // ===== 以下为手写区：自定义接口写在这里，重新生成不会被覆盖 =====
    /** 关联字段名称回填：页面只显示 id 不显示名称的问题统一在这里修 */
    private void fillRefNames(List<WmsInventoryLockVO> rows) {
        refNameResolver.fillSkus(rows, WmsInventoryLockVO::getSkuId, WmsInventoryLockVO::setSkuName);
        refNameResolver.fillLocations(rows, WmsInventoryLockVO::getLocationId, WmsInventoryLockVO::setLocationCode);
    }
}
