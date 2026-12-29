package com.wms_warehouse.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.wms_warehouse.common.result.Result;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * V4.0 F-07/F-10：开放 API 调用方限流与调用日志。
 *
 * <p>挂在 {@code /open/api/v1/**} 上，不改变 V3.3 的 HMAC 验签契约；
 * 超限返回真实 HTTP 429 并落 {@code wms_api_call_log}，限流只作用于外部开放接口，
 * 内网 {@code /internal/**} 业务闭环不受影响。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class OpenApiRateGuard extends OncePerRequestFilter {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (!path.startsWith("/open/api/v1/")) {
            filterChain.doFilter(request, response);
            return;
        }
        String appCode = request.getHeader("X-Open-App");
        long started = System.currentTimeMillis();
        // 鉴权与错误契约一律交还 OpenApiVerifier（缺头/未知应用/停用/错签名为 HTTP 200 + 业务码），
        // 本守卫只做限流与调用日志，不改变 V3.3 既有验签响应契约。
        if (appCode == null || appCode.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        List<Map<String, Object>> apps = jdbcTemplate.queryForList(
                "SELECT rate_limit_per_min, status FROM wms_api_app WHERE app_code=? AND deleted=0 LIMIT 1", appCode);
        if (apps.isEmpty() || !"1".equals(String.valueOf(apps.get(0).get("status")))) {
            filterChain.doFilter(request, response);
            return;
        }
        int limit = Integer.parseInt(String.valueOf(apps.get(0).get("rate_limit_per_min")));
        if (limit > 0) {
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM wms_api_call_log WHERE app_code=? AND create_time >= DATE_SUB(NOW(), INTERVAL 1 MINUTE)",
                    Integer.class, appCode);
            if (count != null && count >= limit) {
                logCall(appCode, path, 429, 0, null, "超过每分钟调用上限 " + limit);
                write(response, 429, 429,
                        "调用频率超限（每分钟上限 " + limit + "）");
                return;
            }
        }
        try {
            filterChain.doFilter(request, response);
            logCall(appCode, path, response.getStatus(), (int) (System.currentTimeMillis() - started), null, null);
        } catch (RuntimeException e) {
            logCall(appCode, path, 500, (int) (System.currentTimeMillis() - started), null, e.getMessage());
            throw e;
        }
    }

    private void logCall(String appCode, String path, int status, int costMs, String requestId, String error) {
        try {
            jdbcTemplate.update("""
                    INSERT INTO wms_api_call_log
                        (app_code, api_path, status_code, cost_ms, request_id, error_msg, create_by)
                    VALUES (?, ?, ?, ?, ?, ?, 'open-guard')
                    """, appCode, path, status, costMs, requestId, error);
        } catch (Exception ignored) {
            // 日志写入失败不影响开放接口主链路
        }
    }

    private void write(HttpServletResponse response, int httpStatus, int code, String msg) throws IOException {
        response.setStatus(httpStatus);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write(objectMapper.writeValueAsString(Result.fail(code, msg)));
    }
}
