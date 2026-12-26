package com.wms_warehouse.common.trace;

import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * Feign 透传 traceId（F-04）。
 *
 * <p>服务间调用（入库→主数据、出库→库存等）都会带上下游同一个 ID，
 * 分布式下才不会出现「上游日志有 ID、下游日志无 ID」的断链。
 *
 * <p>{@code @ConditionalOnClass} 是给网关用的：网关是 WebFlux 且没有 feign，
 * 条件不成立就不装配，不会因为缺类启动失败。
 */
@Component
@ConditionalOnClass(name = "feign.RequestInterceptor")
public class TraceFeignInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        String traceId = TraceContext.get();
        if (StringUtils.hasText(traceId) && !template.headers().containsKey(TraceContext.HEADER)) {
            template.header(TraceContext.HEADER, traceId);
        }
    }
}
