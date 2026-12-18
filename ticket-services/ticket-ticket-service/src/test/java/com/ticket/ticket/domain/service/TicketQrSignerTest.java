package com.ticket.ticket.domain.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TicketQrSignerTest {

    private static final String KEY = "qr-signing-key-0123456789abcdef0123456789abcdef";

    @Test
    @DisplayName("二维码内容包含票码与 64 位 HMAC 签名，且不同票码签名不同")
    void signsTicketCode() {
        TicketQrSigner signer = new TicketQrSigner(KEY);

        String first = signer.sign("ABCDEFGH23456789");
        String second = signer.sign("ABCDEFGH2345678A");

        assertThat(first).matches("TKT1\\.[0-9A-Z]{16}\\.[0-9a-f]{64}");
        assertThat(first).isNotEqualTo(second);
        assertThat(first).startsWith("TKT1.ABCDEFGH23456789.");
    }

    @Test
    @DisplayName("签名密钥缺失或过短时启动失败")
    void rejectsShortKey() {
        assertThatThrownBy(() -> new TicketQrSigner("short"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TICKET_QR_SIGNING_KEY");
    }
}
