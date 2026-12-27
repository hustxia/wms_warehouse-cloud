package com.wms_warehouse.pda.client;

import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/**
 * V3.1 PDA 内部 Feign 调用配置：复用 V2.0 F-08 HMAC-SHA256 签名与 nonce 防重放。
 * 刻意不加 {@code @Configuration}，避免变成全局 Feign 配置。
 */
public class InternalCallConfig {

    @Value("${app.internal.token}")
    private String internalToken;

    @Value("${spring.application.name:wms-pda}")
    private String callerName;

    @Bean
    public RequestInterceptor internalTokenInterceptor() {
        return template -> com.wms_warehouse.common.auth.InternalAuthSigner
                .headers(internalToken, callerName)
                .forEach(template::header);
    }
}
