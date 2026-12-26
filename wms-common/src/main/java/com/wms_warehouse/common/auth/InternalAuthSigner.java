package com.wms_warehouse.common.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * 服务间调用签名（V2.0 F-08）。
 *
 * <p>签名材料 = {@code caller + "\n" + timestamp + "\n" + nonce}，密钥 = 内部令牌
 * {@code app.internal.token}，算法 HMAC-SHA256（十六进制小写）。
 *
 * <p>为什么签名不包含 body/path：Feign 拦截器拿不到「已序列化的请求体」（模板只有 body 对象，
 * 各客户端序列化时机不同）；把可验证的最小集合收敛到「谁在什么时候用哪个一次性随机数」，
 * 配合 5 分钟时间窗 + 服务端 nonce 唯一键，已经足以拦住重放与伪造。
 *
 * <p>网关（WebFlux）没有引入 wms-common，按同一公式在 {@code GatewayInternalSigner} 里留了一份等价实现，
 * 改公式必须两处同步（e2e 有跨服务调用断言兜底）。
 */
public final class InternalAuthSigner {

    public static final String H_TOKEN = "X-Internal-Token";
    public static final String H_CALLER = "X-Internal-Caller";
    public static final String H_TIMESTAMP = "X-Internal-Timestamp";
    public static final String H_NONCE = "X-Internal-Nonce";
    public static final String H_SIGNATURE = "X-Internal-Signature";

    private InternalAuthSigner() {
    }

    public static String newNonce() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String sign(String secret, String caller, String timestamp, String nonce) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String material = (caller == null ? "" : caller) + "\n" + timestamp + "\n" + nonce;
            return HexFormat.of().formatHex(mac.doFinal(material.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("服务间签名计算失败：" + e.getMessage(), e);
        }
    }

    /** 生成一次调用的全部签名头（每次调用都换新 nonce，被截获的旧签名在服务端会被判重放） */
    public static Map<String, String> headers(String secret, String caller) {
        String ts = String.valueOf(System.currentTimeMillis());
        String nonce = newNonce();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put(H_TOKEN, secret);
        headers.put(H_CALLER, caller == null ? "" : caller);
        headers.put(H_TIMESTAMP, ts);
        headers.put(H_NONCE, nonce);
        headers.put(H_SIGNATURE, sign(secret, caller, ts, nonce));
        return headers;
    }

    /** 常量时间比较，避免按字节提前返回泄露签名前缀 */
    public static boolean matches(String expected, String actual) {
        if (expected == null || actual == null) {
            return false;
        }
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }
}
