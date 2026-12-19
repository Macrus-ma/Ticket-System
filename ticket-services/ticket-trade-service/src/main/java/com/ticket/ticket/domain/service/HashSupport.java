package com.ticket.ticket.domain.service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * 哈希工具：证件号使用带密钥的 HMAC-SHA256，避免明文证件号空间小被离线穷举；
 * 设备标识等随机值使用普通 SHA-256 仅做去标识化。
 */
public final class HashSupport {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private HashSupport() {
    }

    public static String hmacSha256Hex(String key, String value) {
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            // 算法由 JDK 固定提供，密钥长度也不受 HMAC 限制，走到这里说明运行环境异常，直接失败比降级成无哈希更安全
            throw new IllegalStateException("计算 HMAC-SHA256 失败", e);
        }
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
