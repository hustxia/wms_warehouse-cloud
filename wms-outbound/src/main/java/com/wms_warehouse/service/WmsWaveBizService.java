package com.wms_warehouse.service;

import com.wms_warehouse.dto.biz.GenerateWaveRequest;

import java.util.Map;

/**
 * V1.2 波次合并与拣货任务确认。
 *
 * <p>波次只做「合并与拆任务」，不直接改库存；任务确认时仍然经
 * {@code InventoryClient.pickItemOrThrow} → 库存中心 {@code InventoryCoreService} 扣减在库，
 * 保证「库存唯一写入口」不被第二条路径破坏。
 */
public interface WmsWaveBizService {

    Map<String, Object> generate(GenerateWaveRequest request);

    Map<String, Object> confirmTask(Long taskId, String requestId);
}
