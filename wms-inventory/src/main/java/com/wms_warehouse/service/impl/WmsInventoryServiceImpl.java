package com.wms_warehouse.service.impl;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wms_warehouse.entity.WmsInventory;
import com.wms_warehouse.mapper.WmsInventoryMapper;
import com.wms_warehouse.service.WmsInventoryService;
import org.springframework.stereotype.Service;

/**
 * 库存表 Service
 */
@Service
@DS("inv")
public class WmsInventoryServiceImpl extends ServiceImpl<WmsInventoryMapper, WmsInventory> implements WmsInventoryService {

    // <gen:begin key="service-body">
    // <gen:end key="service-body">
    // ===== 以下为手写区：自定义方法写在这里，重新生成不会被覆盖 =====
}
