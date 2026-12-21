package com.ticket.trade.service.impl.ticket;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class UserAccountAgeCacheTest {

    @Test
    @DisplayName("命中后返回注册时间，过期后重新回源")
    void cachesAndExpires() {
        UserAccountAgeCache cache = new UserAccountAgeCache();
        LocalDateTime now = LocalDateTime.of(2026, 12, 18, 12, 0);
        LocalDateTime createTime = LocalDateTime.of(2026, 12, 1, 9, 0);

        cache.put(1001L, createTime, now);

        assertThat(cache.getUserCreateTime(1001L, now.plusMinutes(4))).contains(createTime);
        assertThat(cache.getUserCreateTime(1001L, now.plusMinutes(5))).isEmpty();
        assertThat(cache.getUserCreateTime(9999L, now)).isEmpty();
    }

    @Test
    @DisplayName("空注册时间不写缓存，避免把异常数据固化")
    void ignoresMissingCreateTime() {
        UserAccountAgeCache cache = new UserAccountAgeCache();
        LocalDateTime now = LocalDateTime.of(2026, 12, 18, 12, 0);

        cache.put(1002L, null, now);

        assertThat(cache.getUserCreateTime(1002L, now)).isEmpty();
    }
}
