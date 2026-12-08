package com.ticket.gateway.filter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 渠道签名算法单测：签名原文拼装、SHA-256 十六进制、PEM 公钥验签与失败路径。
 * <p>
 * 不启动 Spring，纯 JVM 测试，固定现场生成 RSA 密钥对（不把密钥写进仓库）。
 * </p>
 */
class SignatureVerifierTest {

    private static final byte[] BODY = "{\"orderId\":123,\"amount\":99.00}".getBytes(StandardCharsets.UTF_8);

    @Test
    @DisplayName("签名原文 = method\\n path\\n timestamp\\n nonce\\n sha256Hex(body)")
    void shouldBuildSignContent() throws Exception {
        String content = SignatureVerifier.buildSignContent("POST", "/api/open/orders", "1700000000000", "nonce-1", BODY);

        assertThat(content).isEqualTo("POST\n/api/open/orders\n1700000000000\nnonce-1\n" + sha256Hex(BODY));
    }

    @Test
    @DisplayName("空 body 也要参与签名，等价于空字节的 SHA-256")
    void shouldHashEmptyBody() throws Exception {
        String content = SignatureVerifier.buildSignContent("GET", "/api/open/programs", "1700000000000", "nonce-2", null);

        assertThat(content).isEqualTo("GET\n/api/open/programs\n1700000000000\nnonce-2\n" + sha256Hex(new byte[0]));
    }

    @Test
    @DisplayName("sha256Hex 输出小写十六进制（以 hello 的已知摘要为基准）")
    void shouldHashBodyInLowerCaseHex() {
        assertThat(SignatureVerifier.sha256Hex("hello".getBytes(StandardCharsets.UTF_8)))
                .isEqualTo("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824");
    }

    @Test
    @DisplayName("PEM 公钥验签：正确签名通过，请求体/签名被篡改失败")
    void shouldVerifySignatureAndRejectTampering() throws Exception {
        KeyPair keyPair = generateKeyPair();
        String pem = toPem(keyPair.getPublic().getEncoded());
        String signContent = SignatureVerifier.buildSignContent("POST", "/api/open/orders",
                "1700000000000", "nonce-3", BODY);
        String signature = sign(keyPair.getPrivate(), signContent);

        assertThat(SignatureVerifier.verify(pem, signContent, signature)).isTrue();

        String tamperedContent = SignatureVerifier.buildSignContent("POST", "/api/open/orders",
                "1700000000000", "nonce-3", "{\"orderId\":999}".getBytes(StandardCharsets.UTF_8));
        assertThat(SignatureVerifier.verify(pem, tamperedContent, signature)).isFalse();

        String tamperedSignature = Base64.getEncoder().encodeToString("not-the-real-signature".getBytes(StandardCharsets.UTF_8));
        assertThat(SignatureVerifier.verify(pem, signContent, tamperedSignature)).isFalse();
    }

    @Test
    @DisplayName("公钥为空/格式非法/签名非 Base64 时返回 false 而不是抛异常")
    void shouldFailClosedOnInvalidInput() {
        assertThat(SignatureVerifier.verify(null, "content", "c2ln")).isFalse();
        assertThat(SignatureVerifier.verify("", "content", "c2ln")).isFalse();
        assertThat(SignatureVerifier.verify("not-a-pem", "content", "c2ln")).isFalse();
        assertThat(SignatureVerifier.verify("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----",
                "content", "c2ln")).isFalse();
        assertThat(SignatureVerifier.verify("-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----",
                "content", "not base64!!")).isFalse();
    }

    @Test
    @DisplayName("PEM 公钥带换行/缩进也能正确解析")
    void shouldParsePemWithWhitespace() throws Exception {
        KeyPair keyPair = generateKeyPair();
        String compactPem = "  -----BEGIN PUBLIC KEY-----\n  "
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(keyPair.getPublic().getEncoded())
                + "\n-----END PUBLIC KEY-----  ";

        assertThat(SignatureVerifier.parsePublicKey(compactPem)).isNotNull();
    }

    private static KeyPair generateKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String sign(PrivateKey privateKey, String signContent) throws Exception {
        Signature signature = Signature.getInstance("SHA256withRSA");
        signature.initSign(privateKey);
        signature.update(signContent.getBytes(StandardCharsets.UTF_8));
        return Base64.getEncoder().encodeToString(signature.sign());
    }

    private static String toPem(byte[] encodedKey) {
        return "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encodedKey)
                + "\n-----END PUBLIC KEY-----";
    }

    private static String sha256Hex(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }
}
