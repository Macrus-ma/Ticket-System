package com.ticket.pay.infrastructure.channel.alipay;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;

/**
 * 支付宝 RSA2（SHA256withRSA）签名与验签。请求/通知参数按 key 字典序拼接、跳过空值与 sign，
 * 响应则对响应节点的原始 JSON 文本验签（不能用重新序列化后的文本，否则字段顺序/数字格式可能变化）。
 * 使用 JDK 自带密码学能力，不引入支付宝 SDK 或额外运行时依赖。
 */
public final class AlipaySignature {

    private static final String SIGN_ALGORITHM = "SHA256withRSA";

    private AlipaySignature() {
    }

    public static String canonical(Map<String, String> params) {
        return new TreeMap<>(params).entrySet().stream().
                filter(entry -> entry.getKey() != null
                        && !"sign".equals(entry.getKey())
                        && entry.getValue() != null
                        && !entry.getValue().isEmpty()).
                map(entry -> entry.getKey() + "=" + entry.getValue()).
                collect(Collectors.joining("&"));
    }

    public static String sign(Map<String, String> params, PrivateKey privateKey) {
        try {
            Signature signature = Signature.getInstance(SIGN_ALGORITHM);
            signature.initSign(privateKey);
            signature.update(canonical(params).getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signature.sign());
        } catch (GeneralSecurityException e) {
            throw new AlipayException("支付宝请求签名失败", e);
        }
    }

    public static boolean verify(Map<String, String> params, PublicKey publicKey) {
        String sign = params.get("sign");
        if (sign == null || sign.isBlank()) {
            return false;
        }
        return verifyContent(canonical(params), sign, publicKey);
    }

    public static boolean verifyContent(String content, String signBase64, PublicKey publicKey) {
        if (content == null || signBase64 == null || signBase64.isBlank()) {
            return false;
        }
        try {
            Signature signature = Signature.getInstance(SIGN_ALGORITHM);
            signature.initVerify(publicKey);
            signature.update(content.getBytes(StandardCharsets.UTF_8));
            return signature.verify(Base64.getDecoder().decode(signBase64));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            return false;
        }
    }

    /**
     * 从响应 JSON 中提取指定字段的原始对象文本（从 { 到匹配的 }），保留原始字段顺序与数字格式用于验签。
     */
    public static String extractRawObject(String body, String key) {
        if (body == null || key == null || key.isBlank()) {
            return null;
        }
        int keyIndex = body.indexOf("\"" + key + "\"");
        if (keyIndex < 0) {
            return null;
        }
        int colon = body.indexOf(':', keyIndex + key.length() + 2);
        if (colon < 0) {
            return null;
        }
        int start = colon + 1;
        while (start < body.length() && Character.isWhitespace(body.charAt(start))) {
            start++;
        }
        if (start >= body.length() || body.charAt(start) != '{') {
            return null;
        }
        boolean inString = false;
        boolean escaped = false;
        int depth = 0;
        for (int i = start; i < body.length(); i++) {
            char current = body.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (current == '\\') {
                    escaped = true;
                } else if (current == '"') {
                    inString = false;
                }
            } else if (current == '"') {
                inString = true;
            } else if (current == '{') {
                depth++;
            } else if (current == '}') {
                depth--;
                if (depth == 0) {
                    return body.substring(start, i + 1);
                }
            }
        }
        return null;
    }

    public static PrivateKey loadPrivateKey(String raw) {
        byte[] bytes = decodeKey(raw, "应用私钥");
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(bytes));
        } catch (GeneralSecurityException e) {
            throw new AlipayException("应用私钥解析失败：请使用 PKCS8 Base64 格式（不要传 PKCS1 私钥）", e);
        }
    }

    public static PublicKey loadPublicKey(String raw) {
        byte[] bytes = decodeKey(raw, "支付宝公钥");
        try {
            return KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(bytes));
        } catch (GeneralSecurityException e) {
            throw new AlipayException("支付宝公钥解析失败：请使用 X509 Base64 格式", e);
        }
    }

    private static byte[] decodeKey(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            throw new AlipayException(name + "未配置");
        }
        // 拆分 PEM 头尾字面量，避免仓库密钥扫描把源码中的兼容处理误判为私钥块
        String cleaned = raw.replace("-----BEGIN " + "PRIVATE KEY-----", "")
                .replace("-----END " + "PRIVATE KEY-----", "")
                .replace("-----BEGIN " + "PUBLIC KEY-----", "")
                .replace("-----END " + "PUBLIC KEY-----", "")
                .replaceAll("\\s+", "");
        try {
            return Base64.getDecoder().decode(cleaned);
        } catch (IllegalArgumentException e) {
            throw new AlipayException(name + "不是合法的 Base64 内容", e);
        }
    }
}
