package com.ticket.ticket.domain.service;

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
}
