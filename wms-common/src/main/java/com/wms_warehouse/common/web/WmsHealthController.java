package com.wms_warehouse.common.web;

import com.wms_warehouse.common.mq.MqProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 各服务统一的健康检查（F-04）。放在 wms-common，6 个服务自动都有。
 *
 * <p>为什么不用 spring-boot-starter-actuator：这里要的只有「进程活着 + 数据源能查 + MQ 是否接上」，
 * 自带 actuator 会把 heap/线程/beans 等内部信息一并暴露，反而要额外关端点。
 *
 * <p>聚合视图在库存服务的 {@code /actuator/wms-health}（它同时看得到库存库与消息台账）。
 */
@RestController
@RequestMapping("/internal")
public class WmsHealthController {

    private final Environment environment;

    private final ObjectProvider<JdbcTemplate> jdbcTemplateProvider;

    private final MqProperties mqProperties;

    public WmsHealthController(Environment environment, ObjectProvider<JdbcTemplate> jdbcTemplateProvider,
                               MqProperties mqProperties) {
        this.environment = environment;
        this.jdbcTemplateProvider = jdbcTemplateProvider;
        this.mqProperties = mqProperties;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("service", environment.getProperty("spring.application.name", "unknown"));
        body.put("status", "UP");
        body.put("time", LocalDateTime.now().toString());
        body.put("db", dbUp() ? "UP" : "DOWN");
        body.put("mqEnabled", mqProperties.isEnabled());
        body.put("mqNamesrv", mqProperties.isEnabled() ? mqProperties.getNamesrv() : "-");
        if (!"UP".equals(body.get("db"))) {
            body.put("status", "DEGRADED");
        }
        return body;
    }

    private boolean dbUp() {
        JdbcTemplate jdbcTemplate = jdbcTemplateProvider.getIfAvailable();
        if (jdbcTemplate == null) {
            return false;
        }
        try {
            jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
