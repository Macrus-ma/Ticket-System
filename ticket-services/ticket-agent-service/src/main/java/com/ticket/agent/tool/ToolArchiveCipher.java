package com.ticket.agent.tool;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 工具原始结果加密：AES-256-GCM，随机 12 字节 IV，密文格式为 Base64(iv + ciphertext + tag)。
 * 密钥只来自环境变量 AGENT_TOOL_ARCHIVE_KEY；未配置或格式错误时禁用加密归档，主流程继续。
 */
@Component
public class ToolArchiveCipher {

    private static final Logger log = LoggerFactory.getLogger(ToolArchiveCipher.class);

    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private static final int IV_LENGTH = 12;

    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;

    private final SecureRandom random = new SecureRandom();

    public ToolArchiveCipher(@Value("${AGENT_TOOL_ARCHIVE_KEY:}") String base64Key) {
        this.key = parseKey(base64Key);
        if (this.key == null) {
            log.warn("AGENT_TOOL_ARCHIVE_KEY 未配置或不是 Base64 32 字节，工具原文加密归档已禁用");
        }
    }

    public boolean available() {
        return key != null;
    }

    public String encrypt(String plaintext) {
        if (!available()) {
            throw new IllegalStateException("工具归档密钥未配置");
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("工具原文加密失败", e);
        }
    }

    public String decrypt(String encoded) {
        if (!available()) {
            throw new IllegalStateException("工具归档密钥未配置");
        }
        try {
            byte[] payload = Base64.getDecoder().decode(encoded);
            if (payload.length <= IV_LENGTH) {
                throw new IllegalArgumentException("工具归档密文格式错误");
            }
            byte[] iv = new byte[IV_LENGTH];
            System.arraycopy(payload, 0, iv, 0, IV_LENGTH);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(payload, IV_LENGTH, payload.length - IV_LENGTH),
                    StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            throw new IllegalStateException("工具原文解密失败，请检查 AGENT_TOOL_ARCHIVE_KEY 与密文是否匹配", e);
        }
    }

    private SecretKeySpec parseKey(String base64Key) {
        if (base64Key == null || base64Key.isBlank()) {
            return null;
        }
        try {
            byte[] decoded = Base64.getDecoder().decode(base64Key.trim());
            if (decoded.length != 32) {
                log.warn("AGENT_TOOL_ARCHIVE_KEY 解码后必须为 32 字节，当前为 {} 字节", decoded.length);
                return null;
            }
            return new SecretKeySpec(decoded, "AES");
        } catch (IllegalArgumentException e) {
            log.warn("AGENT_TOOL_ARCHIVE_KEY 不是合法的 Base64 字符串");
            return null;
        }
    }
}
