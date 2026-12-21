package com.ticket.trade.service.impl.ticket;

import com.ticket.trade.rule.ticket.TicketQrSigner;
import com.ticket.trade.service.ticket.TicketQrCodeService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TicketQrCodeServiceTest {

    private static final String KEY = "12345678901234567890123456789012";

    @Test
    @DisplayName("同一票码重复获取二维码返回相同图片，不同票码返回不同内容")
    void returnsStablePngForSameTicket() {
        TicketQrCodeService service = new TicketQrCodeServiceImpl(new TicketQrSigner(KEY));
        String firstContent = service.content("T20261218000001");
        String secondContent = service.content("T20261218000002");
        String first = service.pngBase64(firstContent);
        assertThat(service.pngBase64(firstContent)).isEqualTo(first);
        assertThat(service.pngBase64(secondContent)).isNotEqualTo(first);
        assertThat(service.pngBase64(firstContent)).startsWith("iVBORw0KGgo");
    }
}
