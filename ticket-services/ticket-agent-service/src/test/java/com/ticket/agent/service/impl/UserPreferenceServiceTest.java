package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.cache.AgentKvStore;
import com.ticket.agent.config.AgentMemoryProperties;
import com.ticket.agent.entity.UserPreference;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.support.InMemoryAgentKvStore;
import com.ticket.agent.vo.PreferenceResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * 用户显式偏好单测：用 InMemoryAgentKvStore 验证增删查、TTL、限制与损坏数据降级。
 */
class UserPreferenceServiceTest {

    private static final String KEY_PREFIX = "ticket:agent:preference:";

    private RecordingAgentKvStore kvStore;

    private AgentMemoryProperties properties;

    private ObjectMapper objectMapper;

    private UserPreferenceService service;

    @BeforeEach
    void setUp() {
        kvStore = new RecordingAgentKvStore();
        properties = new AgentMemoryProperties();
        objectMapper = new ObjectMapper();
        service = new UserPreferenceServiceImpl(kvStore, properties, objectMapper);
    }

    @Test
    @DisplayName("默认配置为 7 天、20 条、200 字；添加偏好写入用户键并刷新整键 TTL")
    void addsPreferenceWithDefaultTtlAndRefreshesOnWrite() {
        assertThat(properties.getPreferenceTtlDays()).isEqualTo(7L);
        assertThat(properties.getMaxPreferences()).isEqualTo(20);
        assertThat(properties.getMaxPreferenceLength()).isEqualTo(200);

        long before = System.currentTimeMillis();
        PreferenceResponse first = service.add(1L, " 优先靠中排座位 ");
        long after = System.currentTimeMillis();

        assertThat(first.id()).isNotBlank();
        assertThat(first.content()).isEqualTo("优先靠中排座位");
        LocalDateTime expiresAt = first.expiresAt();
        assertThat(expiresAt).isAfter(LocalDateTime.now().plusDays(6));
        assertThat(expiresAt).isBefore(LocalDateTime.now().plusDays(8));
        assertThat(kvStore.lastKey).isEqualTo(KEY_PREFIX + "1");
        assertThat(kvStore.lastTtl).isEqualTo(Duration.ofDays(7));
        assertThat(kvStore.setTtls).containsExactly(Duration.ofDays(7));

        String raw = kvStore.raw(KEY_PREFIX + "1");
        assertThat(raw).contains("\"content\":\"优先靠中排座位\"").contains("\"expiresAt\"");
        long expiresAtMillis = Long.parseLong(raw.replaceAll(".*\"expiresAt\":(\\d+).*", "$1"));
        assertThat(expiresAtMillis).isBetween(before + Duration.ofDays(7).toMillis(),
                after + Duration.ofDays(7).toMillis());

        service.add(1L, "避免周末场次");
        assertThat(service.list(1L)).extracting(PreferenceResponse::content).
                containsExactly("优先靠中排座位", "避免周末场次");
        assertThat(kvStore.setTtls).containsExactly(Duration.ofDays(7), Duration.ofDays(7));
    }

    @Test
    @DisplayName("自定义 TTL 生效；删除非最后一条刷新 TTL，删除最后一条移除整键")
    void usesConfiguredTtlAndDeletesEmptyKey() {
        properties.setPreferenceTtlDays(3L);
        PreferenceResponse first = service.add(2L, "第一条");
        PreferenceResponse second = service.add(2L, "第二条");
        assertThat(kvStore.setTtls).allMatch(ttl -> ttl.equals(Duration.ofDays(3)));

        service.delete(2L, first.id());
        assertThat(service.list(2L)).extracting(PreferenceResponse::id).containsExactly(second.id());
        assertThat(kvStore.setTtls).hasSize(3).allMatch(ttl -> ttl.equals(Duration.ofDays(3)));
        assertThat(kvStore.raw(KEY_PREFIX + "2")).isNotNull();

        service.delete(2L, second.id());
        assertThat(service.list(2L)).isEmpty();
        assertThat(kvStore.raw(KEY_PREFIX + "2")).isNull();
    }

    @Test
    @DisplayName("偏好按用户隔离，不能删除其他用户的偏好")
    void scopesPreferencesToUser() {
        PreferenceResponse created = service.add(1L, "只属于用户 1");

        assertThat(service.list(2L)).isEmpty();
        Throwable thrown = catchThrowable(() -> service.delete(2L, created.id()));
        assertThat(businessError(thrown).getCode()).isEqualTo(ResultCode.NOT_FOUND.getCode());
        assertThat(service.list(1L)).extracting(PreferenceResponse::content).containsExactly("只属于用户 1");
    }

    @Test
    @DisplayName("空白、超长内容与超出数量上限都会被拒绝")
    void rejectsBlankTooLongAndExcessPreferences() {
        Throwable blank = catchThrowable(() -> service.add(1L, "   "));
        assertThat(businessError(blank).getCode()).isEqualTo(ResultCode.PARAM_INVALID.getCode());
        assertThat(blank.getMessage()).isEqualTo("偏好内容不能为空");

        Throwable tooLong = catchThrowable(() -> service.add(1L, "字".repeat(201)));
        assertThat(businessError(tooLong).getCode()).isEqualTo(ResultCode.PARAM_INVALID.getCode());
        assertThat(tooLong.getMessage()).isEqualTo("偏好内容不能超过 200 字");

        properties.setMaxPreferences(2);
        properties.setMaxPreferenceLength(5);
        service.add(1L, "12345");
        service.add(1L, "abcd");
        Throwable excess = catchThrowable(() -> service.add(1L, "第三条"));
        assertThat(businessError(excess).getCode()).isEqualTo(ResultCode.CONFLICT.getCode());
        assertThat(excess.getMessage()).contains("最多保留 2 条偏好");

        UserPreferenceService shortLimitService = new UserPreferenceServiceImpl(kvStore, properties, objectMapper);
        Throwable overLength = catchThrowable(() -> shortLimitService.add(3L, "123456"));
        assertThat(overLength.getMessage()).isEqualTo("偏好内容不能超过 5 字");
    }

    @Test
    @DisplayName("读取时过滤已过期条目，新增时清理过期项")
    void filtersExpiredItemsOnReadAndWrite() throws Exception {
        long now = System.currentTimeMillis();
        List<UserPreference> stored = List.of(
                new UserPreference("expired", "已过期偏好", now - 1000L),
                new UserPreference("active", "仍有效偏好", now + Duration.ofDays(2).toMillis()));
        kvStore.put(KEY_PREFIX + "1", objectMapper.writeValueAsString(stored), Duration.ofDays(7));

        assertThat(service.list(1L)).extracting(PreferenceResponse::id).containsExactly("active");

        PreferenceResponse added = service.add(1L, "新偏好");
        String raw = kvStore.raw(KEY_PREFIX + "1");
        assertThat(raw).contains("仍有效偏好").contains("新偏好").doesNotContain("已过期偏好");
        assertThat(service.list(1L)).extracting(PreferenceResponse::id).containsExactly("active", added.id());
    }

    @Test
    @DisplayName("JSON 损坏时返回空列表，下一次新增覆盖修复损坏数据")
    void treatsCorruptedJsonAsEmptyAndRecoversOnWrite() {
        kvStore.put(KEY_PREFIX + "1", "{broken-json", Duration.ofDays(7));

        assertThat(service.list(1L)).isEmpty();

        PreferenceResponse added = service.add(1L, "修复后的偏好");
        assertThat(service.list(1L)).extracting(PreferenceResponse::id).containsExactly(added.id());
        assertThat(kvStore.raw(KEY_PREFIX + "1")).contains("修复后的偏好");
    }

    @Test
    @DisplayName("KV 不可用时列表、新增、删除都抛出可读业务异常")
    void throwsReadableBusinessExceptionWhenKvUnavailable() {
        PreferenceResponse created = service.add(1L, "先写入一条");
        kvStore.setAvailable(false);

        Throwable listThrown = catchThrowable(() -> service.list(1L));
        assertThat(businessError(listThrown).getCode()).isEqualTo(ResultCode.SERVICE_UNAVAILABLE.getCode());
        assertThat(listThrown.getMessage()).isEqualTo("偏好存储暂时不可用，请稍后重试");

        Throwable addThrown = catchThrowable(() -> service.add(1L, "再写一条"));
        assertThat(businessError(addThrown).getMessage()).isEqualTo("偏好存储暂时不可用，请稍后重试");

        Throwable deleteThrown = catchThrowable(() -> service.delete(1L, created.id()));
        assertThat(businessError(deleteThrown).getMessage()).isEqualTo("偏好存储暂时不可用，请稍后重试");
    }

    private static BusinessException businessError(Throwable thrown) {
        assertThat(thrown).isInstanceOf(BusinessException.class);
        return (BusinessException) thrown;
    }

    /**
     * 在 InMemoryAgentKvStore 外包一层，记录每次写入传入的 TTL 与键，验证“写入时刷新整键 TTL”。
     */
    private static final class RecordingAgentKvStore implements AgentKvStore {

        private final InMemoryAgentKvStore delegate = new InMemoryAgentKvStore();

        private final List<Duration> setTtls = new ArrayList<>();

        private Duration lastTtl;

        private String lastKey;

        void setAvailable(boolean available) {
            delegate.setAvailable(available);
        }

        void put(String key, String value, Duration ttl) {
            delegate.set(key, value, ttl);
        }

        String raw(String key) {
            return delegate.get(key).orElse(null);
        }

        @Override
        public Optional<String> get(String key) {
            return delegate.get(key);
        }

        @Override
        public void set(String key, String value, Duration ttl) {
            lastKey = key;
            lastTtl = ttl;
            setTtls.add(ttl);
            delegate.set(key, value, ttl);
        }

        @Override
        public boolean setIfAbsent(String key, String value, Duration ttl) {
            return delegate.setIfAbsent(key, value, ttl);
        }

        @Override
        public Optional<String> take(String key) {
            return delegate.take(key);
        }

        @Override
        public void delete(String key) {
            delegate.delete(key);
        }

        @Override
        public long increment(String key, long delta, Duration ttl) {
            return delegate.increment(key, delta, ttl);
        }

        @Override
        public boolean compareAndSet(String key, String expectedValue, String newValue, Duration ttl) {
            lastKey = key;
            lastTtl = ttl;
            setTtls.add(ttl);
            return delegate.compareAndSet(key, expectedValue, newValue, ttl);
        }

        @Override
        public boolean compareAndDelete(String key, String expectedValue) {
            return delegate.compareAndDelete(key, expectedValue);
        }
    }
}
