package com.wms_warehouse.service.impl;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wms_warehouse.entity.WmsStocktakeItem;
import com.wms_warehouse.mapper.WmsStocktakeItemMapper;
import com.wms_warehouse.service.WmsStocktakeItemService;
import org.springframework.stereotype.Service;

/**
 * 盘点明细表 Service
 */
@Service
@DS("inv")
public class WmsStocktakeItemServiceImpl extends ServiceImpl<WmsStocktakeItemMapper, WmsStocktakeItem> implements WmsStocktakeItemService {

    // <gen:begin key="service-body">
    // <gen:end key="service-body">
    // ===== 以下为手写区：自定义方法写在这里，重新生成不会被覆盖 =====
}
