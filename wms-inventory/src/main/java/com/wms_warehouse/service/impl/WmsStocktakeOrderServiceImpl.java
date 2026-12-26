package com.wms_warehouse.service.impl;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wms_warehouse.entity.WmsStocktakeOrder;
import com.wms_warehouse.mapper.WmsStocktakeOrderMapper;
import com.wms_warehouse.service.WmsStocktakeOrderService;
import org.springframework.stereotype.Service;

/**
 * 盘点单表 Service
 */
@Service
@DS("inv")
public class WmsStocktakeOrderServiceImpl extends ServiceImpl<WmsStocktakeOrderMapper, WmsStocktakeOrder> implements WmsStocktakeOrderService {

    // <gen:begin key="service-body">
    // <gen:end key="service-body">
    // ===== 以下为手写区：自定义方法写在这里，重新生成不会被覆盖 =====
}
