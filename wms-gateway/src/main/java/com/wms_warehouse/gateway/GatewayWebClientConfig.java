package com.wms_warehouse.gateway;

import org.springframework.cloud.client.loadbalancer.LoadBalanced;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * 网关的负载均衡 WebClient：鉴权过滤器按服务名 {@code wms-system} 调用，经 Nacos 发现实例。
 */
@Configuration
public class GatewayWebClientConfig {

    @Bean
    @LoadBalanced
    public WebClient.Builder loadBalancedWebClientBuilder() {
        return WebClient.builder();
    }
}
