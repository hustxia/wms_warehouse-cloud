package com.wms_warehouse.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 网关统一鉴权（V2.0 F-08）。
 *
 * <p>职责：在请求进入任何业务服务之前先把「有没有登录」判掉，并把身份传给下游；下游服务
 * 仍保留各自的 {@code AuthContextFilter} 做二次校验（防绕过网关直连端口）。
 *
 * <p>判定顺序：
 * <ol>
 *   <li>OPTIONS 预检直接放行（浏览器不带 Authorization）；</li>
 *   <li>白名单路径（登录/验证码/探活/文档/字典）无 token 放行；</li>
 *   <li>非白名单且无 Bearer token → 401；</li>
 *   <li>有 token → 调 wms-system {@code /internal/auth/verify}（带服务间签名头）：
 *       返回 code=200 则把 username 写进 {@code X-User-Name} 透传；否则 401。</li>
 * </ol>
 *
 * <p>为什么不让网关直接查 sys_session：网关不连数据库，保持「无状态网关」，会话口径只留在
 * wms-system 一处（TokenStore），换存储（Redis 等）不用改网关。
 */
@Component
public class GatewayAuthFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(GatewayAuthFilter.class);

    private static final String BEARER = "Bearer ";

    private static final List<String> WHITE_LIST = List.of(
            "/auth/login", "/auth/captcha", "/health", "/actuator",
            "/v3/api-docs", "/swagger-ui", "/swagger-resources", "/error",
            "/img", "/system/dict", "/dict", "/shop",
            // V3.3 F-01 开放接口：外部系统无登录态，由 wms-outbound 的 OpenApiVerifier 校验 HMAC 签名
            "/open");

    private final WebClient webClient;

    @Value("${app.internal.token}")
    private String internalToken;

    @Value("${spring.application.name:wms-gateway}")
    private String caller;

    public GatewayAuthFilter(WebClient.Builder loadBalancedWebClientBuilder) {
        this.webClient = loadBalancedWebClientBuilder.build();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        String path = request.getURI().getPath();
        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        boolean hasBearer = authorization != null && authorization.startsWith(BEARER);

        if (!hasBearer) {
            if (isWhiteListed(path)) {
                return chain.filter(exchange);
            }
            return reject(exchange, HttpStatus.UNAUTHORIZED, "未登录或缺少访问令牌");
        }

        String token = authorization.substring(BEARER.length());
        String ts = String.valueOf(System.currentTimeMillis());
        String nonce = GatewayInternalSigner.newNonce();
        String signature = GatewayInternalSigner.sign(internalToken, caller, ts, nonce);

        return webClient.get()
                .uri("http://wms-system/internal/auth/verify?token={token}", token)
                .header("X-Internal-Token", internalToken)
                .header("X-Internal-Caller", caller)
                .header("X-Internal-Timestamp", ts)
                .header("X-Internal-Nonce", nonce)
                .header("X-Internal-Signature", signature)
                .exchangeToMono(resp -> resp.bodyToMono(JsonNode.class)
                        .defaultIfEmpty(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()))
                .flatMap(body -> {
                    if (body.path("code").asInt() == 200) {
                        String username = body.path("data").path("username").asText("");
                        if (!username.isEmpty()) {
                            ServerHttpRequest mutated = request.mutate()
                                    .header("X-User-Name", username)
                                    .build();
                            return chain.filter(exchange.mutate().request(mutated).build());
                        }
                    }
                    String msg = body.path("msg").asText("登录状态已失效，请重新登录");
                    return reject(exchange, HttpStatus.UNAUTHORIZED, msg);
                })
                .onErrorResume(e -> {
                    log.warn("网关鉴权调用 wms-system 失败：{}", e.getMessage());
                    return reject(exchange, HttpStatus.UNAUTHORIZED, "登录校验服务不可用，请稍后重试");
                });
    }

    private static boolean isWhiteListed(String path) {
        for (String prefix : WHITE_LIST) {
            if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }

    private static Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, String msg) {
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":" + status.value() + ",\"msg\":\"" + msg.replace("\"", "'") + "\",\"data\":null}";
        DataBuffer buffer = exchange.getResponse().bufferFactory()
                .wrap(body.getBytes(StandardCharsets.UTF_8));
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return -100;
    }
}
