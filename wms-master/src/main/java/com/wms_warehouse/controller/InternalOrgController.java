package com.wms_warehouse.controller;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.Result;
import com.wms_warehouse.common.result.ResultCode;
import com.wms_warehouse.service.V80MasterService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 组织范围内部接口（服务间调用，网关不路由）。
 *
 * <p>wms_org / sys_user_org 归 wms-master 所有，其它模块要判断「这条单子当前用户能不能看」
 * 不应该各自去 join 这两张表——表是共享的，规则不共享。因此由 master 提供 {@code /internal/org/scope}，
 * 其它域只需要按返回的 orgIds 过滤，语义天然一致（含「org_id 为空算默认组织」这条口径）。
 *
 * <p>返回可能为空集：<b>空集 = 无可见组织（fail-closed）</b>，调用方应返回空列表而不是报错。
 */
@Tag(name = "组织范围内部接口", description = "仅供服务间调用，网关不路由")
@RestController
@RequestMapping("/internal/org")
public class InternalOrgController {

    private static final String TOKEN_HEADER = "X-Internal-Token";

    @Value("${app.internal.token}")
    private String internalToken;

    @Autowired
    private V80MasterService masterService;

    /**
     * 取某个用户的组织范围。
     *
     * @param username 目标用户；不传则取当前调用上下文里的登录用户（当前无上下文 → 不限制，系统态）
     * @param orgId    可选：顺带问「这个组织该用户能不能访问」，返回 canAccessOrg
     */
    @Operation(summary = "取组织范围（空集=无可见组织，fail-closed）")
    @GetMapping("/scope")
    public Result<Map<String, Object>> scope(@RequestHeader(value = TOKEN_HEADER, required = false) String token,
                                             @RequestParam(value = "username", required = false) String username,
                                             @RequestParam(value = "orgId", required = false) Long orgId) {
        checkToken(token);
        V80MasterService.OrgScope scope = masterService.scopeOf(username);
        Map<String, Object> out = new LinkedHashMap<>(scope.toView());
        out.put("username", username);
        out.put("defaultOrgId", scope.defaultOrgId() == null ? null : String.valueOf(scope.defaultOrgId()));
        if (orgId != null) {
            boolean can = !scope.restricted() || scope.allowed().contains(orgId);
            out.put("orgId", String.valueOf(orgId));
            out.put("canAccessOrg", can);
        }
        return Result.ok(out);
    }

    private void checkToken(String token) {
        if (!StringUtils.hasText(token) || !token.equals(internalToken)) {
            throw new BusinessException(ResultCode.FORBIDDEN.getCode(), "内部调用令牌无效");
        }
    }
}
