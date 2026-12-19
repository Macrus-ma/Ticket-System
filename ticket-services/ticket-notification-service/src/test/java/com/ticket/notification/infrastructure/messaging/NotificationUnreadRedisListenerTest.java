package com.ticket.notification.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.notification.application.NotificationSseRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.Message;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class NotificationUnreadRedisListenerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final NotificationInstanceIdentity identity = new NotificationInstanceIdentity();
    private final RecordingRegistry registry = new RecordingRegistry();
    private final NotificationUnreadRedisListener listener =
            new NotificationUnreadRedisListener(objectMapper, identity, registry);

    @Test
    @DisplayName("其它实例发布的未读数变化会推给本机连接")
    void deliversOtherInstanceBroadcast() throws Exception {
        listener.onMessage(message("other-instance", 7L, 5), null);

        assertThat(registry.sent).containsExactly("7:5");
    }

    @Test
    @DisplayName("本实例发布的消息被 Redis 回送时忽略，避免重复推送")
    void ignoresOwnBroadcast() throws Exception {
        listener.onMessage(message(identity.id(), 7L, 5), null);

        assertThat(registry.sent).isEmpty();
    }

    private Message message(String instanceId, Long userId, long unreadCount) throws Exception {
        byte[] body = objectMapper.writeValueAsBytes(
                new NotificationUnreadBroadcast(instanceId, userId, unreadCount));
        return new Message() {
            @Override
            public byte[] getBody() {
                return body;
            }

            @Override
            public byte[] getChannel() {
                return "ticket:notification:unread".getBytes(StandardCharsets.UTF_8);
            }
        };
    }

    private static final class RecordingRegistry extends NotificationSseRegistry {

        private final List<String> sent = new ArrayList<>();

        @Override
        public void sendToUser(Long userId, long unreadCount) {
            sent.add(userId + ":" + unreadCount);
        }
    }
}
