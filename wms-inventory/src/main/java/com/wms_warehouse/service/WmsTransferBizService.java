package com.wms_warehouse.service;

import java.util.Map;

/**
 * V1.2 同仓移库闭环。
 *
 * <p>与入库/出库不同，移库完全发生在库存中心一个进程内，因此不需要 Feign / 内部令牌：
 * 「库存唯一写入口」由进程拓扑直接保证。一次执行写两条 {@code TRANSFER} 流水
 * （来源 -qty、目标 +qty），任一失败全部回滚。
 */
public interface WmsTransferBizService {

    Map<String, Object> execute(Long transferId, String requestId);
}
