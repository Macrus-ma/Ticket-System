package com.ticket.agent.application.pii;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class PiiMaskingContextTest {

    @Test
    @DisplayName("手机号/身份证/邮箱/银行卡脱敏为稳定占位符，姓名和长订单号不被误伤")
    void masksStrongIdentifiersAndKeepsNamesAndOrderNumbers() {
        PiiMaskingContext context = new PiiMaskingContext();
        String original = "联系人张三，手机13800138000，备用手机13900139000，"
                + "身份证11010519491231002X，邮箱alice@example.com，卡号4111111111111111，"
                + "订单号12345678901234567890123，再次确认手机13800138000。";

        String masked = context.mask(original);

        assertThat(masked).doesNotContain("13800138000", "13900139000", "11010519491231002X",
                "alice@example.com", "4111111111111111");
        assertThat(masked).contains("张三", "12345678901234567890123");
        assertThat(count(masked, "__PII_PHONE_1__")).isEqualTo(2);
        assertThat(masked).contains("__PII_PHONE_2__", "__PII_ID_CARD_1__", "__PII_EMAIL_1__", "__PII_BANK_CARD_1__");
        assertThat(context.restore(masked)).isEqualTo(original);
    }

    @Test
    @DisplayName("Luhn 不满足的 16~19 位数字不按银行卡脱敏")
    void doesNotMaskNonLuhnLongNumbers() {
        PiiMaskingContext context = new PiiMaskingContext();
        String text = "编号6222021234567890123";
        assertThat(context.mask(text)).isEqualTo(text);
    }

    @Test
    @DisplayName("流式还原能跨 chunk 拼接被拆开的占位符")
    void restoresPlaceholderSplitAcrossChunks() {
        PiiMaskingContext context = new PiiMaskingContext();
        String masked = context.mask("联系13800138000结束");
        assertThat(masked).isEqualTo("联系__PII_PHONE_1__结束");
        PiiMaskingContext.StreamingRestorer restorer = context.streamingRestorer();
        String first = restorer.append("联系__PII_PHO");
        String second = restorer.append("NE_1__结束");
        assertThat(first).isEqualTo("联系");
        assertThat(second).isEqualTo("13800138000结束");
        assertThat(restorer.flush()).isEmpty();
    }

    @Test
    @DisplayName("确认单恢复快照后继续追加新占位符不会与旧占位符冲突")
    void restoresFromSnapshotAndAvoidsIndexCollision() {
        PiiMaskingContext original = new PiiMaskingContext();
        original.mask("13800138000");
        PiiMaskingContext restored = new PiiMaskingContext(Map.copyOf(original.snapshot()));
        String maskedNew = restored.mask("13900139000");
        assertThat(maskedNew).isNotEqualTo("__PII_PHONE_1__");
        assertThat(restored.restore(maskedNew)).isEqualTo("13900139000");
        assertThat(restored.restore("__PII_PHONE_1__")).isEqualTo("13800138000");
    }

    @Test
    @DisplayName("流式过程中新增的工具结果占位符也能跨 chunk 还原")
    void restoresPlaceholderAddedAfterRestorerCreation() {
        PiiMaskingContext context = new PiiMaskingContext();
        PiiMaskingContext.StreamingRestorer restorer = context.streamingRestorer();
        // 模拟工具结果在流式开始后才写入新占位符
        String masked = context.mask("联系13800138000结束");
        assertThat(restorer.append("联系__PII_PHO")).isEqualTo("联系");
        assertThat(restorer.append("NE_1__结束")).isEqualTo("13800138000结束");
        assertThat(restorer.flush()).isEmpty();
    }

    private static int count(String text, String token) {
        return text.split(java.util.regex.Pattern.quote(token), -1).length - 1;
    }
}
