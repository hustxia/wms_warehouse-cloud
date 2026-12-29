package com.wms_warehouse.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wms_warehouse.common.auth.InternalAuthSigner;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.idempotent.WmsIdempotentService;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.entity.WmsOpenApp;
import com.wms_warehouse.mapper.WmsOpenAppMapper;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V3.3 F-01 开放接口验签。
 *
 * <p>校验顺序固定：应用存在 → 应用启用 → 时间窗（±5 分钟）→ 签名 → nonce 未用过。
 * 先查库再验签是为了让「停用」优先于「签名错误」——运维停掉应用后，
 * 外部系统应当立刻看到「已停用」，而不是先被签名报错误导。
 *
 * <p>什么进签名材料：{@code appCode + "\n" + timestamp + "\n" + nonce}，与
 * {@link InternalAuthSigner} 同公式。不含 body：本版沿用服务间签名的最小可验证集合，
 * 防篡改 body 留给 V4.0 开放平台（需求文档「待确认」已登记）。
 */
@Slf4j
@Service
public class OpenApiVerifier {

    public static final String H_APP = "X-Open-App";
    public static final String H_TIMESTAMP = "X-Open-Timestamp";
    public static final String H_NONCE = "X-Open-Nonce";
    public static final String H_SIGNATURE = "X-Open-Signature";

    /** 允许的时钟偏差（毫秒） */
    private static final long TIME_WINDOW_MS = 5 * 60 * 1000L;

    @Autowired
    private WmsOpenAppMapper appMapper;

    @Autowired
    private WmsIdempotentService idempotentService;

    /** 验签通过返回应用配置；任何一步失败抛 {@link BizCode#BIZ_FAIL} 业务异常 */
    public WmsOpenApp verify(HttpServletRequest request) {
        String appCode = request.getHeader(H_APP);
        String timestamp = request.getHeader(H_TIMESTAMP);
        String nonce = request.getHeader(H_NONCE);
        String signature = request.getHeader(H_SIGNATURE);
        if (!StringUtils.hasText(appCode) || !StringUtils.hasText(timestamp)
                || !StringUtils.hasText(nonce) || !StringUtils.hasText(signature)) {
            throw new BusinessException(BizCode.BIZ_FAIL,
                    "缺少开放接口签名头（X-Open-App/Timestamp/Nonce/Signature）");
        }
        WmsOpenApp app = appMapper.selectOne(new LambdaQueryWrapper<WmsOpenApp>()
                .eq(WmsOpenApp::getAppCode, appCode).last("LIMIT 1"));
        if (app == null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "应用不存在：" + appCode);
        }
        if (app.getStatus() == null || app.getStatus() != 1) {
            throw new BusinessException(BizCode.BIZ_FAIL, "应用已停用：" + appCode);
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "时间戳格式错误，必须为毫秒值");
        }
        if (Math.abs(System.currentTimeMillis() - ts) > TIME_WINDOW_MS) {
            throw new BusinessException(BizCode.BIZ_FAIL, "请求已过期（时间戳超出 ±5 分钟）");
        }
        String expected = InternalAuthSigner.sign(app.getAppSecret(), appCode, timestamp, nonce);
        if (!InternalAuthSigner.matches(expected, signature)) {
            throw new BusinessException(BizCode.BIZ_FAIL, "签名校验失败");
        }
        // nonce 用请求日志表挡重放：唯一键在库上，集群内多实例同样有效
        String nonceKey = "open-nonce:" + nonce;
        Map<String, Object> replayed = idempotentService.beginOrReplay(nonceKey, "OPEN_NONCE", appCode);
        if (replayed != null) {
            throw new BusinessException(BizCode.BIZ_FAIL, "请求已重放（nonce 已被使用）");
        }
        Map<String, Object> ok = new LinkedHashMap<>();
        ok.put("appCode", appCode);
        idempotentService.finish(nonceKey, ok);
        return app;
    }
}
