package com.ticket.agent.tool;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ToolArchiveCipherTest {

    @Test
    @DisplayName("AES-GCM 加密原文可往返解密且密文不包含明文")
    void encryptsAndDecryptsRawResult() {
        String key = Base64.getEncoder().encodeToString(new byte[32]);
        ToolArchiveCipher cipher = new ToolArchiveCipher(key);
        String raw = "订单号：ORD-9001-001，手机号：13800138000";

        String encrypted = cipher.encrypt(raw);

        assertThat(encrypted).isNotBlank().doesNotContain("ORD-9001-001", "13800138000");
        assertThat(cipher.decrypt(encrypted)).isEqualTo(raw);
    }

    @Test
    @DisplayName("缺少归档密钥时禁用加密并拒绝解密")
    void disablesWhenKeyMissing() {
        ToolArchiveCipher cipher = new ToolArchiveCipher("");

        assertThat(cipher.available()).isFalse();
        assertThatThrownBy(() -> cipher.encrypt("原文")).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> cipher.decrypt("密文")).isInstanceOf(IllegalStateException.class);
    }
}
