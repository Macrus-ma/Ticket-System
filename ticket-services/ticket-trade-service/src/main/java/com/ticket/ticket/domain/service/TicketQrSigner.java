package com.ticket.ticket.domain.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Optional;

/**
 * 二维码内容签名：TKT1.&lt;票码&gt;.&lt;HMAC-SHA256 十六进制&gt;。
 * 核销端先验签再查库，随机猜测的二维码不会打到数据库；票码本身不包含个人信息。
 */
public final class TicketQrSigner {

    private static final int MIN_KEY_LENGTH = 32;
    private static final String PREFIX = "TKT1.";

    private final String key;

    public TicketQrSigner(String key) {
        if (key == null || key.trim().length() < MIN_KEY_LENGTH) {
            throw new IllegalStateException("TICKET_QR_SIGNING_KEY 未配置或长度不足 " + MIN_KEY_LENGTH + " 位");
        }
        this.key = key.trim();
    }

    public String sign(String ticketCode) {
        return PREFIX + ticketCode + "." + HashSupport.hmacSha256Hex(key, ticketCode);
    }

    /** 校验二维码内容签名并返回票码；格式错误、签名不符或内容被篡改都返回空 */
    public Optional<String> verify(String content) {
        if (content == null || !content.startsWith(PREFIX)) {
            return Optional.empty();
        }
        String rest = content.substring(PREFIX.length());
        int separator = rest.lastIndexOf('.');
        if (separator <= 0 || separator == rest.length() - 1) {
            return Optional.empty();
        }
        String ticketCode = rest.substring(0, separator);
        String signature = rest.substring(separator + 1);
        String expected = HashSupport.hmacSha256Hex(key, ticketCode);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8))) {
            return Optional.empty();
        }
        return Optional.of(ticketCode);
    }
}
