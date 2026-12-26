package com.wms_warehouse.system;

import com.wms_warehouse.common.auth.TokenStore;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.result.ResultCode;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 网关统一鉴权用的会话校验端点（V2.0 F-08）。
 *
 * <p>只有网关会调（{@code /internal/**} 不外网路由，且经 {@code InternalAuthFilter} 验签）。
 * 网关拿到合法 username 后透传 {@code X-User-Name} 给下游；下游的 {@code AuthContextFilter}
 * 仍会按 Authorization 再校验一次（「二次校验」，防止绕过网关直连服务）。
 */
@Tag(name = "内部-会话校验")
@RestController
@RequestMapping("/internal/auth")
public class InternalAuthController {

    private final TokenStore tokenStore;

    public InternalAuthController(TokenStore tokenStore) {
        this.tokenStore = tokenStore;
    }

    @Operation(summary = "校验会话令牌，返回用户名")
    @GetMapping("/verify")
    public Result<Map<String, Object>> verify(@RequestParam("token") String token) {
        if (!StringUtils.hasText(token)) {
            throw new BusinessException(ResultCode.UNAUTHORIZED.getCode(), "缺少访问令牌");
        }
        String username = tokenStore.usernameOf(token);
        if (username == null) {
            throw new BusinessException(ResultCode.UNAUTHORIZED.getCode(), "登录状态已失效，请重新登录");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", username);
        return Result.ok(data);
    }
}
