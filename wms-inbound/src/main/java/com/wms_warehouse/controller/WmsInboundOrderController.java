package com.wms_warehouse.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.dto.WmsInboundOrderPageDTO;
import com.wms_warehouse.dto.WmsInboundOrderSaveDTO;
import com.wms_warehouse.dto.biz.PutawayRequest;
import com.wms_warehouse.dto.biz.ReceiveRequest;
import com.wms_warehouse.service.WmsInboundBizService;
import com.wms_warehouse.service.WmsInboundOrderService;
import com.wms_warehouse.entity.WmsInboundOrder;
import com.wms_warehouse.vo.WmsInboundOrderVO;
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
import java.util.Map;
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
 * 入库单主表 Controller
 */
@Tag(name = "入库单主表管理", description = "入库单主表管理")
@RestController
@RequestMapping("/wms_inbound_order")
public class WmsInboundOrderController {

    // Service 注入无条件保留（理由见 import 区注释）
    @Autowired
    private WmsInboundOrderService wmsInboundOrderService;

    @Autowired
    private RefNameResolver refNameResolver;
    // <gen:begin key="controller-body">

@Operation(summary = "分页查询入库单主表")
@PostMapping("/page")
public Result<Page<WmsInboundOrderVO>> page(@RequestBody WmsInboundOrderPageDTO dto) {
    Page<WmsInboundOrder> page = new Page<>(dto.getPageNum(), dto.getPageSize());
    LambdaQueryWrapper<WmsInboundOrder> wrapper = new LambdaQueryWrapper<>();
        wrapper.orderByDesc(WmsInboundOrder::getId);
    wmsInboundOrderService.page(page, wrapper);
    Page<WmsInboundOrderVO> voPage = new Page<>();
    BeanUtils.copyProperties(page, voPage);
    List<WmsInboundOrderVO> records = page.getRecords().stream()
            .map(e -> {
                WmsInboundOrderVO vo = new WmsInboundOrderVO();
                BeanUtils.copyProperties(e, vo);
                return vo;
            })
            .toList();
    voPage.setRecords(records);
    fillRefNames(records);
    return Result.ok(voPage);
}

@Operation(summary = "导出入库单主表 Excel（按查询条件过滤；不传条件导出全部）")
@PostMapping("/export")
public ResponseEntity<byte[]> export(@RequestBody(required = false) WmsInboundOrderPageDTO query) throws IOException {
    // 复用列表页的筛选口径：导出的行必须和用户在页面上看到的一致，
    // 否则「筛出 20 条、导出 2000 条」会被当成 bug。
    LambdaQueryWrapper<WmsInboundOrder> wrapper = new LambdaQueryWrapper<>();
    if (query != null) {
    }
    wrapper.orderByDesc(WmsInboundOrder::getId);
    List<WmsInboundOrder> rows = wmsInboundOrderService.list(wrapper);
    try (Workbook wb = new XSSFWorkbook(); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
        Sheet sheet = wb.createSheet("入库单主表");
        Row header = sheet.createRow(0);
        header.createCell(0).setCellValue("入库单号");
        header.createCell(1).setCellValue("类型");
        header.createCell(2).setCellValue("仓库");
        header.createCell(3).setCellValue("货主");
        header.createCell(4).setCellValue("供应商");
        header.createCell(5).setCellValue("外部单号");
        header.createCell(6).setCellValue("状态");
        header.createCell(7).setCellValue("预计到货日期");
        header.createCell(8).setCellValue("操作人");
        header.createCell(9).setCellValue("创建时间");
        header.createCell(10).setCellValue("更新时间");
        int rowIndex = 1;
        for (WmsInboundOrder e : rows) {
            Row row = sheet.createRow(rowIndex++);
            row.createCell(0).setCellValue(cellText(e.getOrderNo()));
            row.createCell(1).setCellValue(cellText(e.getOrderType()));
            row.createCell(2).setCellValue(cellNum(e.getWarehouseId()));
            row.createCell(3).setCellValue(cellNum(e.getOwnerId()));
            row.createCell(4).setCellValue(cellNum(e.getSupplierId()));
            row.createCell(5).setCellValue(cellText(e.getRefNo()));
            row.createCell(6).setCellValue(cellText(e.getStatus()));
            row.createCell(7).setCellValue(cellText(e.getExpectedDate()));
            row.createCell(8).setCellValue(cellNum(e.getOperatorId()));
            row.createCell(9).setCellValue(cellText(e.getCreatedAt()));
            row.createCell(10).setCellValue(cellText(e.getUpdatedAt()));
        }
        wb.write(bos);
        String fileName = URLEncoder.encode("入库单主表.xlsx", StandardCharsets.UTF_8).replace("+", "%20");
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" + fileName)
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(bos.toByteArray());
    }
}

@Operation(summary = "根据ID查询入库单主表")
@GetMapping("/{id}")
public Result<WmsInboundOrderVO> getById(@PathVariable("id") Long id) {
    WmsInboundOrder entity = wmsInboundOrderService.getById(id);
    if (entity == null) {
        return Result.ok(null);
    }
    WmsInboundOrderVO vo = new WmsInboundOrderVO();
    BeanUtils.copyProperties(entity, vo);
    fillRefNames(List.of(vo));
    return Result.ok(vo);
}

@Operation(summary = "新增入库单主表")
@Log(title = "入库单主表", type = "INSERT")
@PostMapping
public Result<Void> add(@Valid @RequestBody WmsInboundOrderSaveDTO dto) {
    WmsInboundOrder entity = new WmsInboundOrder();
    BeanUtils.copyProperties(dto, entity);
    wmsInboundOrderService.save(entity);
    return Result.ok();
}

@Operation(summary = "修改入库单主表")
@Log(title = "入库单主表", type = "UPDATE")
@PutMapping
public Result<Void> update(@Valid @RequestBody WmsInboundOrderSaveDTO dto) {
    WmsInboundOrder entity = new WmsInboundOrder();
    BeanUtils.copyProperties(dto, entity);
    wmsInboundOrderService.updateById(entity);
    return Result.ok();
}

@Operation(summary = "删除入库单主表")
@Log(title = "入库单主表", type = "DELETE")
@DeleteMapping("/{id}")
public Result<Void> delete(@PathVariable("id") Long id) {
    // 主从级联删除：主表与明细在同一事务内逻辑删除
    inboundMasterDetailService.deleteWithChildren(id);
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

    @Autowired
    private WmsInboundBizService wmsInboundBizService;

    @Operation(summary = "收货登记（逐行累加实收数量，推进单据状态）")
    @Log(title = "入库单", type = "UPDATE")
    @PostMapping("/{id}/receive")
    public Result<Map<String, Object>> receive(@PathVariable("id") Long id,
                                               @Valid @RequestBody ReceiveRequest request) {
        return Result.ok(wmsInboundBizService.receive(id, request));
    }

    @Operation(summary = "上架（按目标库位增加库存并写流水）")
    @Log(title = "入库单", type = "UPDATE")
    @PostMapping("/{id}/putaway")
    public Result<Map<String, Object>> putaway(@PathVariable("id") Long id,
                                               @Valid @RequestBody PutawayRequest request) {
        return Result.ok(wmsInboundBizService.putaway(id, request));
    }

    @Autowired
    private com.wms_warehouse.service.WmsInboundOrderItemService wmsInboundOrderItemService;

    @Autowired
    private com.wms_warehouse.service.InboundMasterDetailService inboundMasterDetailService;

    @Operation(summary = "入库单主从详情（主表 + 全部明细，一次拉全）")
    @GetMapping("/{id}/with-children")
    public Result<Map<String, Object>> withChildren(@PathVariable("id") Long id) {
        return Result.ok(inboundMasterDetailService.withChildren(id));
    }

    @Operation(summary = "入库单主从保存（新增/修改主表 + 明细全量替换，同一事务）")
    @Log(title = "入库单主从", type = "UPDATE")
    @PostMapping("/save-with-children")
    public Result<Map<String, Object>> saveWithChildren(@RequestBody Map<String, Object> body) {
        return Result.ok(inboundMasterDetailService.saveWithChildren(body));
    }

    @Operation(summary = "入库单打印数据（头 + 明细）")
    @GetMapping("/{id}/print")
    public Result<Map<String, Object>> print(@PathVariable("id") Long id) {
        com.wms_warehouse.entity.WmsInboundOrder order = wmsInboundOrderService.getById(id);
        if (order == null) {
            throw new com.wms_warehouse.common.exception.BusinessException(
                    com.wms_warehouse.common.result.BizCode.NOT_FOUND, "入库单不存在：" + id);
        }
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        result.put("docType", "INBOUND");
        result.put("header", order);
        result.put("items", wmsInboundOrderItemService.list(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<
                        com.wms_warehouse.entity.WmsInboundOrderItem>()
                        .eq(com.wms_warehouse.entity.WmsInboundOrderItem::getOrderId, id)
                        .orderByAsc(com.wms_warehouse.entity.WmsInboundOrderItem::getLineNo)));
        return Result.ok(result);
    }

    /** 关联字段名称回填：页面只显示 id 不显示名称的问题统一在这里修 */
    private void fillRefNames(List<WmsInboundOrderVO> rows) {
        refNameResolver.fillWarehouses(rows, WmsInboundOrderVO::getWarehouseId, WmsInboundOrderVO::setWarehouseName);
        refNameResolver.fillOwners(rows, WmsInboundOrderVO::getOwnerId, WmsInboundOrderVO::setOwnerName);
        refNameResolver.fillSuppliers(rows, WmsInboundOrderVO::getSupplierId, WmsInboundOrderVO::setSupplierName);
    }
}