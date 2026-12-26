package com.wms_warehouse.common.mq;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 消息台账 Mapper。
 *
 * <p>注意：新增的公共 Mapper 包必须被各服务的 {@code @MapperScan} 覆盖，
 * 否则启动报 "Invalid bound statement"。本包已加入 6 个服务的扫描列表。
 */
@Mapper
public interface WmsMqMessageMapper extends BaseMapper<WmsMqMessage> {
}
