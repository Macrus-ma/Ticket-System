package com.ticket.user.infrastructure.security;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 实名证件号 AES-GCM 加解密工具。
 * <p>
 * 密文格式 Base64(iv || ciphertext || tag)，每次加密使用随机 12 字节 IV，因此相同明文得到不同密文。
 * 密钥必须由环境变量 DATA_KEY 注入（Base64 编码的 32 字节），禁止硬编码。
 */
public final class AesGcmCipher {

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_LENGTH_BITS = 128;
    private static final int KEY_LENGTH = 32;

    private final SecretKey key;
    private final SecureRandom secureRandom = new SecureRandom();

    private AesGcmCipher(SecretKey key) {
        this.key = key;
    }

    /**
     * 从 Base64 密钥创建实例。
     */
    public static AesGcmCipher fromBase64(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            throw new IllegalStateException("ticket.security.data-key（DATA_KEY）必须配置为 Base64 编码的 32 字节密钥");
        }
        byte[] keyBytes;
        try {
            keyBytes = Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "ticket.security.data-key（DATA_KEY）不是合法的 Base64 字符串，请用 Base64 编码的 32 字节密钥", e);
        }
        if (keyBytes.length != KEY_LENGTH) {
            throw new IllegalStateException("ticket.security.data-key（DATA_KEY）解码后必须为 32 字节，当前为 "
                    + keyBytes.length + " 字节，请重新生成");
        }
        return new AesGcmCipher(new SecretKeySpec(keyBytes, "AES"));
    }

    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) {
            return plain;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] cipherBytes = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] output = new byte[IV_LENGTH + cipherBytes.length];
            System.arraycopy(iv, 0, output, 0, IV_LENGTH);
            System.arraycopy(cipherBytes, 0, output, IV_LENGTH, cipherBytes.length);
            return Base64.getEncoder().encodeToString(output);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("证件号加密失败，请检查 DATA_KEY 配置是否可用", e);
        }
    }

    public String decrypt(String cipherText) {
        if (cipherText == null || cipherText.isEmpty()) {
            return cipherText;
        }
        try {
            byte[] input = Base64.getDecoder().decode(cipherText);
            if (input.length <= IV_LENGTH) {
                throw new IllegalStateException("证件号密文格式不正确，缺少初始化向量或认证标签");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(input, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BITS, iv));
            byte[] plainBytes = cipher.doFinal(input, IV_LENGTH, input.length - IV_LENGTH);
            return new String(plainBytes, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("证件号解密失败，请确认 DATA_KEY 与写入时一致", e);
        }
    }
}
