package com.wms_warehouse.gateway;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 网关侧服务间签名（V2.0 F-08）。
 *
 * <p>网关是 WebFlux 反应式栈，不引入 wms-common（servlet/webmvc），所以按与
 * {@code com.wms_warehouse.common.auth.InternalAuthSigner} **完全相同的公式**留一份小实现：
 * HMAC-SHA256(secret=内部令牌, data=caller + "\n" + timestamp + "\n" + nonce)。
 * 两处必须同步修改；e2e 里「网关调用 /internal/auth/verify 成功」就是跨实现的契约校验。
 */
final class GatewayInternalSigner {

    private GatewayInternalSigner() {
    }

    static String sign(String secret, String caller, String timestamp, String nonce) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String material = caller + "\n" + timestamp + "\n" + nonce;
            return HexFormat.of().formatHex(mac.doFinal(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("网关签名计算失败：" + e.getMessage(), e);
        }
    }

    static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }
}
