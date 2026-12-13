package com.ticket.gateway.filter;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HexFormat;

/**
 * 渠道签名算法（纯函数，不依赖 Spring，方便单元测试）。
 *
 * <h2>签名规范（与 base-data 文档保持一致）</h2>
 * <pre>
 * signContent = method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + sha256Hex(rawBody)
 * signature   = Base64(SHA256withRSA(signContent))
 * </pre>
 * <ul>
 *     <li>{@code method}：HTTP 方法，大写，例如 POST；</li>
 *     <li>{@code path}：网关收到的原始请求路径（含 /api 前缀，尚未 StripPrefix）；</li>
 *     <li>{@code timestamp}：X-Timestamp 头里的原始字符串（毫秒时间戳），必须按原样参与签名，
 *         不能先转成 long 再拼字符串，否则前导零 / 精度差异会导致验签失败；</li>
 *     <li>{@code nonce}：X-Nonce 头原始字符串；</li>
 *     <li>{@code sha256Hex(rawBody)}：请求体原始字节的 SHA-256 小写十六进制；空 body 也要参与（空串的哈希）。</li>
 * </ul>
 * <p>
 * 公钥来自渠道管理端配置（PEM 格式），验签失败一律返回 false 而不是抛异常，
 * 由过滤器统一转成 403，避免把密钥解析细节泄露给调用方。
 * </p>
 */
public final class SignatureVerifier {

    private static final String SIGN_ALGORITHM = "SHA256withRSA";
    private static final String KEY_ALGORITHM = "RSA";
    private static final String SHA_256 = "SHA-256";
    private static final String PEM_BEGIN = "-----BEGIN PUBLIC KEY-----";
    private static final String PEM_END = "-----END PUBLIC KEY-----";

    private static final HexFormat HEX = HexFormat.of();

    private SignatureVerifier() {
    }

    /** 按规范拼接签名原文；body 为 null 时按空字节处理 */
    public static String buildSignContent(String method, String path, String timestamp, String nonce, byte[] body) {
        byte[] rawBody = body == null ? new byte[0] : body;
        return method + "\n" + path + "\n" + timestamp + "\n" + nonce + "\n" + sha256Hex(rawBody);
    }

    /** 请求体 SHA-256，小写十六进制 */
    public static String sha256Hex(byte[] data) {
        try {
            return HEX.formatHex(MessageDigest.getInstance(SHA_256).digest(data));
        } catch (NoSuchAlgorithmException e) {
            // JDK 必然内置 SHA-256，走到这里说明运行环境被破坏
            throw new IllegalStateException("当前 JDK 缺少 SHA-256 算法", e);
        }
    }

    /**
     * 用 PEM 公钥验证签名。
     *
     * @param publicKeyPem    PEM 格式 RSA 公钥（GET 接口/后台配置可能带换行与首尾标记）
     * @param signContent     签名原文
     * @param signatureBase64 Base64 编码的签名值
     * @return 验签通过返回 true；任何格式/密钥问题都返回 false
     */
    public static boolean verify(String publicKeyPem, String signContent, String signatureBase64) {
        if (publicKeyPem == null || publicKeyPem.isBlank()
                || signContent == null
                || signatureBase64 == null || signatureBase64.isBlank()) {
            return false;
        }
        try {
            PublicKey publicKey = parsePublicKey(publicKeyPem);
            Signature verifier = Signature.getInstance(SIGN_ALGORITHM);
            verifier.initVerify(publicKey);
            verifier.update(signContent.getBytes(StandardCharsets.UTF_8));
            return verifier.verify(Base64.getDecoder().decode(signatureBase64.trim()));
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // 公钥损坏 / 签名不是合法 Base64 / 签名长度不符，统一按验签失败处理
            return false;
        }
    }

    /** 解析 PEM 公钥：去掉首尾标记与所有空白后按 X.509 SubjectPublicKeyInfo 解码 */
    static PublicKey parsePublicKey(String publicKeyPem) throws GeneralSecurityException {
        String base64 = publicKeyPem.
                replace(PEM_BEGIN, "").
                replace(PEM_END, "").
                replaceAll("\\s", "");
        byte[] encoded = Base64.getDecoder().decode(base64);
        return KeyFactory.getInstance(KEY_ALGORITHM).generatePublic(new X509EncodedKeySpec(encoded));
    }
}
