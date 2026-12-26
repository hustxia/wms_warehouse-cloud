package com.wms_warehouse.gateway;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * 网关链路入口（F-04）：X-Trace-Id 在这里生成/透传，请求头带给下游、响应头回给调用方。
 *
 * <p>排在最前（{@code HIGHEST_PRECEDENCE}）：未鉴权的 401 请求也要有 traceId，
 * 这种日志最需要排查。网关自己只打一行摘要（{@code [trace] ...}），
 * 下游服务由 {@code TraceIdFilter} 接着放进 MDC。
 */
@Component
public class GatewayTraceFilter implements GlobalFilter, Ordered {

    public static final String HEADER = "X-Trace-Id";

    private static final Logger log = LoggerFactory.getLogger(GatewayTraceFilter.class);

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String traceId = exchange.getRequest().getHeaders().getFirst(HEADER);
        if (!StringUtils.hasText(traceId)) {
            traceId = newId();
        }
        String finalTraceId = traceId;
        log.info("[trace] {} {} traceId={}", exchange.getRequest().getMethod(),
                exchange.getRequest().getPath().value(), finalTraceId);
        ServerWebExchange mutated = exchange.mutate()
                .request(req -> req.headers(h -> h.set(HEADER, finalTraceId)))
                .build();
        // 下游 TraceIdFilter 会回显同名响应头；网关只在响应没有该头时补（401 短路等场景），
        // 否则 Netty 会把两个值拼成「a, a」。
        mutated.getResponse().beforeCommit(() -> {
            if (!mutated.getResponse().getHeaders().containsKey(HEADER)) {
                mutated.getResponse().getHeaders().set(HEADER, finalTraceId);
            }
            return Mono.empty();
        });
        return chain.filter(mutated);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    /** 与 TraceContext.newId 同格式：32 位 UUID 去横线后取前 16 位 */
    static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
