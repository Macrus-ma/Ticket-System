package com.ticket.notification.infrastructure.channel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationEmailTemplateTest {

    private final NotificationEmailTemplate template = new NotificationEmailTemplate();

    @Test
    @DisplayName("HTML 与纯文本都包含标题正文，HTML 对动态内容做转义并保留换行")
    void rendersEscapedHtmlAndPlainText() {
        String html = template.html("出票成功 <测试>", "第一行\n<script>alert(1)</script>");
        String plain = template.plainText("出票成功", "第一行\n第二行");

        assertThat(html).contains("Ticket System", "出票成功 &lt;测试&gt;",
                "第一行<br>&lt;script&gt;alert(1)&lt;/script&gt;");
        assertThat(html).doesNotContain("<script>");
        assertThat(plain).contains("出票成功", "第一行\n第二行", "请勿直接回复");
    }
}
