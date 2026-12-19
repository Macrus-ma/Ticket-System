package com.ticket.notification.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单实例 SSE 连接注册表。按用户保存多个浏览器标签页连接，断线/超时/发送失败时主动移除。
 * 跨实例广播由 Redis Pub/Sub 触发，注册表只负责本 JVM 内已建立的连接。
 */
@Component
public class NotificationSseRegistry {

    private static final Logger log = LoggerFactory.getLogger(NotificationSseRegistry.class);

    private final Map<Long, Set<SseEmitter>> emitters = new ConcurrentHashMap<>();

    public void register(Long userId, SseEmitter emitter) {
        emitters.computeIfAbsent(userId, ignored -> ConcurrentHashMap.newKeySet()).add(emitter);
        emitter.onCompletion(() -> remove(userId, emitter));
        emitter.onTimeout(() -> remove(userId, emitter));
        emitter.onError(error -> remove(userId, emitter));
    }

    public void sendToUser(Long userId, long unreadCount) {
        Set<SseEmitter> userEmitters = emitters.get(userId);
        if (userEmitters == null) {
            return;
        }
        for (SseEmitter emitter : List.copyOf(userEmitters)) {
            sendToEmitter(userId, emitter, unreadCount);
        }
    }

    public void sendToEmitter(Long userId, SseEmitter emitter, long unreadCount) {
        try {
            synchronized (emitter) {
                emitter.send(SseEmitter.event().name("unread").data(Long.toString(unreadCount)));
            }
        } catch (IOException | RuntimeException e) {
            log.debug("通知未读数 SSE 发送失败，移除连接 userId={}", userId);
            remove(userId, emitter);
        }
    }

    public void heartbeat() {
        emitters.forEach((userId, userEmitters) -> {
            for (SseEmitter emitter : List.copyOf(userEmitters)) {
                try {
                    synchronized (emitter) {
                        emitter.send(SseEmitter.event().comment("keepalive"));
                    }
                } catch (IOException | RuntimeException e) {
                    log.debug("通知 SSE 心跳发送失败，移除连接 userId={}", userId);
                    remove(userId, emitter);
                }
            }
        });
    }

    private void remove(Long userId, SseEmitter emitter) {
        emitters.computeIfPresent(userId, (ignored, userEmitters) -> {
            userEmitters.remove(emitter);
            return userEmitters.isEmpty() ? null : userEmitters;
        });
    }
}
