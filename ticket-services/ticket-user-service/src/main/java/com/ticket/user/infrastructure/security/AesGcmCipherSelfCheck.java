package com.ticket.user.infrastructure.security;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * AES-GCM 工具自测入口。
 * <p>
 * 本地仓库没有测试框架依赖，因此用 main 方法做可执行自测；生产代码不调用。
 * 运行方式（编译后）：
 * <pre>
 * java -cp target/classes com.ticket.user.infrastructure.security.AesGcmCipherSelfCheck
 * </pre>
 */
public final class AesGcmCipherSelfCheck {

    private AesGcmCipherSelfCheck() {
    }

    public static void main(String[] args) {
        String base64Key = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8));
        AesGcmCipher cipher = AesGcmCipher.fromBase64(base64Key);

        String plain = "110101199003071234";
        String first = cipher.encrypt(plain);
        String second = cipher.encrypt(plain);
        assertEquals(plain, cipher.decrypt(first), "解密结果与原文不一致");
        assertTrue(!first.equals(second), "相同明文两次加密应产生不同密文（随机 IV）");
        assertTrue(!first.contains(plain), "密文中不应出现明文");

        // 篡改密文应解密失败，证明 GCM 认证标签生效
        byte[] raw = Base64.getDecoder().decode(first);
        raw[raw.length - 1] = (byte) (raw[raw.length - 1] ^ 0xFF);
        boolean detected = false;
        try {
            cipher.decrypt(Base64.getEncoder().encodeToString(raw));
        } catch (IllegalStateException expected) {
            detected = true;
        }
        assertTrue(detected, "篡改密文未被检测到");

        // 非法密钥长度必须给出明确失败，而不是悄悄用错密钥
        boolean rejected = false;
        try {
            AesGcmCipher.fromBase64(Base64.getEncoder().encodeToString(new byte[16]));
        } catch (IllegalStateException expected) {
            rejected = true;
        }
        assertTrue(rejected, "16 字节密钥应被拒绝");

        System.out.println("AesGcmCipher 自测通过：加解密、随机 IV、篡改检测、密钥长度校验");
    }

    private static void assertEquals(String expected, String actual, String message) {
        if (!expected.equals(actual)) {
            throw new IllegalStateException(message + "，expected=" + expected + ", actual=" + actual);
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) {
            throw new IllegalStateException(message);
        }
    }
}
