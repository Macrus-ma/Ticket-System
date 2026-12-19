package com.ticket.ticket.domain.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdNumberHasherTest {

    private static final String KEY = "0123456789abcdef0123456789abcdef-test-key";

    @Test
    @DisplayName("同一证件不同格式归一化后哈希一致")
    void normalizesBeforeHashing() {
        IdNumberHasher hasher = new IdNumberHasher(KEY);

        String plain = hasher.hash("110101199001011234");
        String spaced = hasher.hash(" 110101 19900101 1234 ");
        String fullWidth = hasher.hash("１１０１０１１９９００１０１１２３４");

        assertThat(spaced).isEqualTo(plain).isEqualTo(fullWidth);
        assertThat(plain).hasSize(64).matches("[0-9a-f]+");
    }

    @Test
    @DisplayName("不同证件与不同密钥产生不同哈希")
    void differentInputOrKeyChangesHash() {
        IdNumberHasher hasher = new IdNumberHasher(KEY);
        IdNumberHasher otherKey = new IdNumberHasher("another-0123456789abcdef0123456789abcdef");

        assertThat(hasher.hash("110101199001011234")).isNotEqualTo(hasher.hash("110101199001011235"));
        assertThat(hasher.hash("110101199001011234")).isNotEqualTo(otherKey.hash("110101199001011234"));
    }

    @Test
    @DisplayName("提取后四位并保留短证件原值")
    void extractsLastFour() {
        assertThat(IdNumberHasher.last4("110101199001011234")).isEqualTo("1234");
        assertThat(IdNumberHasher.last4("AB12")).isEqualTo("AB12");
        assertThat(IdNumberHasher.last4("ab 12")).isEqualTo("AB12");
    }

    @Test
    @DisplayName("密钥缺失或过短时启动失败")
    void rejectsShortKey() {
        assertThatThrownBy(() -> new IdNumberHasher("short"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TICKET_ID_HMAC_KEY");
    }
}
