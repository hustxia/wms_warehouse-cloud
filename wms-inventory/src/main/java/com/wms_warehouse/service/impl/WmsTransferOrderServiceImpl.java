package com.wms_warehouse.service.impl;

import com.baomidou.dynamic.datasource.annotation.DS;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.wms_warehouse.entity.WmsTransferOrder;
import com.wms_warehouse.mapper.WmsTransferOrderMapper;
import com.wms_warehouse.service.WmsTransferOrderService;
import org.springframework.stereotype.Service;

/**
 * 移库单表 Service
 */
@Service
@DS("inv")
public class WmsTransferOrderServiceImpl extends ServiceImpl<WmsTransferOrderMapper, WmsTransferOrder> implements WmsTransferOrderService {

    // <gen:begin key="service-body">
    // <gen:end key="service-body">
    // ===== 以下为手写区：自定义方法写在这里，重新生成不会被覆盖 =====
}
