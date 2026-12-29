package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.pda.entity.WmsPrinter;
import com.wms_warehouse.pda.mapper.WmsPrinterMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.3 F-03 打印机档案：CRUD + 默认机互斥 + 启用机下拉。
 *
 * <p>本版不接硬件驱动，档案只承担「选择、留痕、停用管理」；
 * 停用机不出现在 {@link #options(Long)}，避免渲染时选中已停用设备。
 */
@Service
public class WmsPrinterService {

    @Autowired
    private WmsPrinterMapper printerMapper;

    public Map<String, Object> page(Integer pageNum, Integer pageSize, String keyword,
                                    Integer status, Long warehouseId) {
        Page<WmsPrinter> page = printerMapper.selectPage(
                new Page<>(pageNum == null ? 1 : pageNum, pageSize == null ? 20 : pageSize),
                new LambdaQueryWrapper<WmsPrinter>()
                        .and(StringUtils.hasText(keyword), w -> w
                                .like(WmsPrinter::getPrinterCode, keyword)
                                .or().like(WmsPrinter::getPrinterName, keyword))
                        .eq(status != null, WmsPrinter::getStatus, status)
                        .eq(warehouseId != null, WmsPrinter::getWarehouseId, warehouseId)
                        .orderByAsc(WmsPrinter::getWarehouseId, WmsPrinter::getId));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("records", page.getRecords());
        out.put("total", page.getTotal());
        return out;
    }

    /** 可选打印机：仅启用机；warehouseId 为空时返回全部启用机。 */
    public List<WmsPrinter> options(Long warehouseId) {
        return printerMapper.selectList(new LambdaQueryWrapper<WmsPrinter>()
                .eq(WmsPrinter::getStatus, 1)
                .eq(warehouseId != null, WmsPrinter::getWarehouseId, warehouseId)
                .orderByDesc(WmsPrinter::getIsDefault).orderByAsc(WmsPrinter::getId));
    }

    public WmsPrinter detail(Long id) {
        WmsPrinter p = printerMapper.selectById(id);
        if (p == null) {
            throw new BusinessException(BizCode.NOT_FOUND, "打印机不存在");
        }
        return p;
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> add(WmsPrinter printer) {
        requireFields(printer);
        if (printerMapper.selectCount(new LambdaQueryWrapper<WmsPrinter>()
                .eq(WmsPrinter::getPrinterCode, printer.getPrinterCode())) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "打印机编码已存在：" + printer.getPrinterCode());
        }
        printer.setId(null);
        if (printer.getStatus() == null) {
            printer.setStatus(1);
        }
        if (printer.getIsDefault() == null) {
            printer.setIsDefault(0);
        }
        printerMapper.insert(printer);
        if (printer.getIsDefault() == 1) {
            clearOtherDefault(printer.getWarehouseId(), printer.getId());
        }
        return Map.of("id", String.valueOf(printer.getId()));
    }

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> update(WmsPrinter printer) {
        if (printer.getId() == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "id 不能为空");
        }
        requireFields(printer);
        WmsPrinter old = detail(printer.getId());
        if (printerMapper.selectCount(new LambdaQueryWrapper<WmsPrinter>()
                .eq(WmsPrinter::getPrinterCode, printer.getPrinterCode())
                .ne(WmsPrinter::getId, printer.getId())) > 0) {
            throw new BusinessException(BizCode.BIZ_FAIL, "打印机编码已存在：" + printer.getPrinterCode());
        }
        printerMapper.updateById(printer);
        if (printer.getIsDefault() != null && printer.getIsDefault() == 1) {
            clearOtherDefault(printer.getWarehouseId() == null ? old.getWarehouseId() : printer.getWarehouseId(),
                    printer.getId());
        }
        return Map.of("updated", 1);
    }

    public Map<String, Object> remove(Long id) {
        detail(id);
        return Map.of("deleted", printerMapper.deleteById(id));
    }

    /** 设默认机：同仓其他机置 0，事务内两条 UPDATE 保证默认机唯一。 */
    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> setDefault(Long id) {
        WmsPrinter p = detail(id);
        if (p.getStatus() == null || p.getStatus() != 1) {
            throw new BusinessException(BizCode.BIZ_FAIL, "打印机已停用：" + p.getPrinterCode());
        }
        printerMapper.update(null, new LambdaUpdateWrapper<WmsPrinter>()
                .eq(WmsPrinter::getWarehouseId, p.getWarehouseId())
                .ne(WmsPrinter::getId, id)
                .set(WmsPrinter::getIsDefault, 0));
        printerMapper.update(null, new LambdaUpdateWrapper<WmsPrinter>()
                .eq(WmsPrinter::getId, id)
                .set(WmsPrinter::getIsDefault, 1));
        return Map.of("id", String.valueOf(id), "isDefault", 1);
    }

    private void clearOtherDefault(Long warehouseId, Long keepId) {
        printerMapper.update(null, new LambdaUpdateWrapper<WmsPrinter>()
                .eq(warehouseId != null, WmsPrinter::getWarehouseId, warehouseId)
                .ne(WmsPrinter::getId, keepId)
                .set(WmsPrinter::getIsDefault, 0));
    }

    private static void requireFields(WmsPrinter p) {
        if (!StringUtils.hasText(p.getPrinterCode()) || !StringUtils.hasText(p.getPrinterName())) {
            throw new BusinessException(BizCode.BIZ_FAIL, "printerCode/printerName 不能为空");
        }
    }
}
