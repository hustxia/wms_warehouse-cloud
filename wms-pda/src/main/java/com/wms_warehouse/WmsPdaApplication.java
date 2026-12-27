package com.wms_warehouse;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * V3.1 PDA 作业服务：只写自己 4 张主库表，库存/单据写操作经签名 Feign 调既有业务服务。
 */
@EnableFeignClients
@SpringBootApplication
@MapperScan(markerInterface = com.baomidou.mybatisplus.core.mapper.BaseMapper.class,
        basePackages = {"com.wms_warehouse.common.log", "com.wms_warehouse.common.idempotent",
                "com.wms_warehouse.common.mq", "com.wms_warehouse.pda.mapper"})
public class WmsPdaApplication {

    public static void main(String[] args) {
        SpringApplication.run(WmsPdaApplication.class, args);
    }
}
