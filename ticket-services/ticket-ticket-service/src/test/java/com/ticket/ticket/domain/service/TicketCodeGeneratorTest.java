package com.ticket.ticket.domain.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class TicketCodeGeneratorTest {

    private static final String ALLOWED = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

    @Test
    @DisplayName("票码固定 16 位且只含去混淆的 Crockford Base32 字符")
    void generatesSixteenCrockfordCharacters() {
        for (int index = 0; index < 200; index++) {
            String code = TicketCodeGenerator.generate();

            assertThat(code).hasSize(16);
            assertThat(code.chars().allMatch(ch -> ALLOWED.indexOf(ch) >= 0)).isTrue();
            assertThat(code).doesNotContain("I", "L", "O", "U");
        }
    }

    @Test
    @DisplayName("连续生成票码不重复")
    void generatesUniqueCodes() {
        Set<String> codes = new HashSet<>();
        for (int index = 0; index < 2000; index++) {
            codes.add(TicketCodeGenerator.generate());
        }

        assertThat(codes).hasSize(2000);
    }
}
