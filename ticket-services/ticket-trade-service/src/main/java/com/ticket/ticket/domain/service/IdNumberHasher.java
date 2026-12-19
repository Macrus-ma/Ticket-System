package com.ticket.ticket.domain.service;

import java.text.Normalizer;
import java.util.Locale;

/**
 * 证件号归一化、后 4 位提取与带密钥哈希。票务库只保存哈希与后 4 位，不保存明文证件号。
 */
public final class IdNumberHasher {

    private static final int MIN_KEY_LENGTH = 32;

    private final String key;

    public IdNumberHasher(String key) {
        if (key == null || key.trim().length() < MIN_KEY_LENGTH) {
            throw new IllegalStateException("TICKET_ID_HMAC_KEY 未配置或长度不足 " + MIN_KEY_LENGTH + " 位");
        }
        this.key = key.trim();
    }

    public String hash(String rawIdNumber) {
        if (rawIdNumber == null || rawIdNumber.isBlank()) {
            throw new IllegalArgumentException("证件号不能为空");
        }
        return HashSupport.hmacSha256Hex(key, normalize(rawIdNumber));
    }

    /** 全角转半角、去空白、转大写，避免同一证件因输入格式不同被当成不同人 */
    public static String normalize(String raw) {
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    public static String last4(String raw) {
        String normalized = normalize(raw);
        return normalized.length() <= 4 ? normalized : normalized.substring(normalized.length() - 4);
    }
}
