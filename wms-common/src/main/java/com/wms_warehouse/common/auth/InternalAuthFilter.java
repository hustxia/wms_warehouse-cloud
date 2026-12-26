package com.wms_warehouse.common.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 服务间调用验签（V2.0 F-08）：{@code /internal/**} 不再只认一把静态令牌。
 *
 * <p>校验顺序与失败原因（全部 403，便于 e2e/运维一眼分辨）：
 * <ol>
 *   <li>令牌不匹配 → 令牌无效；</li>
 *   <li>缺少时间戳/nonce/签名头 → 未签名；</li>
 *   <li>时间戳与服务器偏差超过 5 分钟 → 过期签名；</li>
 *   <li>HMAC 不匹配 → 签名错误（伪造或换了密钥）；</li>
 *   <li>nonce 已存在（{@code wms_internal_nonce} 唯一键冲突）→ 重放被拒。</li>
 * </ol>
 *
 * <p>例外：{@code /internal/health} 免签——它只回服务名/UP/数据源可达，属探活不属业务数据，
 * 监控与手工 curl 需要能直接打；其余内部端点一律验签。
 *
 * <p>过滤器里写 nonce 用的是主库（{@code wms_warehouse}）：库存服务虽双数据源，但过滤器不经
 * {@code @DS} 切面，默认落 primary=master，正是 nonce 表所在库。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class InternalAuthFilter extends OncePerRequestFilter {

    /** 时间窗：5 分钟，与需求一致 */
    private static final long WINDOW_MS = 5 * 60 * 1000L;

    @Value("${app.internal.token}")
    private String internalToken;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = pathOf(request);
        return !path.startsWith("/internal/") || "/internal/health".equals(path);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String token = request.getHeader(InternalAuthSigner.H_TOKEN);
        if (!StringUtils.hasText(token) || !token.equals(internalToken)) {
            reject(response, "内部调用令牌无效");
            return;
        }
        String ts = request.getHeader(InternalAuthSigner.H_TIMESTAMP);
        String nonce = request.getHeader(InternalAuthSigner.H_NONCE);
        String signature = request.getHeader(InternalAuthSigner.H_SIGNATURE);
        String caller = request.getHeader(InternalAuthSigner.H_CALLER);
        if (!StringUtils.hasText(ts) || !StringUtils.hasText(nonce) || !StringUtils.hasText(signature)) {
            reject(response, "缺少服务间签名头（需 X-Internal-Timestamp / X-Internal-Nonce / X-Internal-Signature）");
            return;
        }
        if (nonce.length() > 64 || caller != null && caller.length() > 64) {
            reject(response, "签名头长度超限");
            return;
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(ts);
        } catch (NumberFormatException e) {
            reject(response, "签名时间戳格式非法");
            return;
        }
        if (Math.abs(System.currentTimeMillis() - timestamp) > WINDOW_MS) {
            reject(response, "签名时间戳超出 5 分钟窗口");
            return;
        }
        String expected = InternalAuthSigner.sign(internalToken, caller, ts, nonce);
        if (!InternalAuthSigner.matches(expected, signature)) {
            reject(response, "服务间签名校验失败");
            return;
        }
        try {
            jdbcTemplate.update("INSERT INTO wms_internal_nonce (nonce, caller) VALUES (?, ?)",
                    nonce, caller == null ? "" : caller);
        } catch (DuplicateKeyException e) {
            reject(response, "签名 nonce 已使用（重放被拒）");
            return;
        } catch (Exception e) {
            reject(response, "签名 nonce 落库失败（数据源不可用）");
            return;
        }
        // 窗口外的 nonce 已无校验意义，顺手清掉，避免表无限增长
        try {
            jdbcTemplate.update("DELETE FROM wms_internal_nonce WHERE create_time < DATE_SUB(NOW(), INTERVAL 10 MINUTE)");
        } catch (Exception ignored) {
            // 清理失败不影响本次校验
        }
        chain.doFilter(request, response);
    }

    private static String pathOf(HttpServletRequest request) {
        String path = request.getRequestURI();
        String contextPath = request.getContextPath();
        if (StringUtils.hasText(contextPath) && path.startsWith(contextPath)) {
            path = path.substring(contextPath.length());
        }
        return path;
    }

    private static void reject(HttpServletResponse response, String msg) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setCharacterEncoding("UTF-8");
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"code\":403,\"msg\":\"" + msg + "\"}");
    }
}
