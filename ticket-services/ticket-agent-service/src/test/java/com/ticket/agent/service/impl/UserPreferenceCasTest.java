package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.config.AgentMemoryProperties;
import com.ticket.agent.service.UserPreferenceService;
import com.ticket.agent.support.InMemoryAgentKvStore;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class UserPreferenceCasTest {

    @Test
    @DisplayName("并发添加偏好通过比较并设置不丢更新")
    void concurrentAddsDoNotLoseUpdates() throws Exception {
        AgentMemoryProperties properties = new AgentMemoryProperties();
        properties.setMaxPreferences(100);
        UserPreferenceService service = new UserPreferenceServiceImpl(new InMemoryAgentKvStore(), properties,
                new ObjectMapper());
        int count = 12;
        ExecutorService executor = Executors.newFixedThreadPool(count);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(count);
        try {
            for (int index = 0; index < count; index++) {
                String content = "偏好-" + index;
                executor.submit(() -> {
                    try {
                        start.await();
                        service.add(9001L, content);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            executor.shutdownNow();
        }

        List<String> contents = service.list(9001L).stream().map(item -> item.content()).toList();
        assertThat(contents).hasSize(count).doesNotHaveDuplicates();
    }
}
