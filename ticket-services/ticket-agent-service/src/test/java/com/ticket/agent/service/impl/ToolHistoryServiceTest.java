package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.config.ToolHistoryProperties;
import com.ticket.agent.entity.ToolArchiveEntry;
import com.ticket.agent.enums.AssistantType;
import com.ticket.agent.metrics.AiMetrics;
import com.ticket.agent.repository.ToolArchiveRepository;
import com.ticket.agent.support.InMemoryAgentKvStore;
import com.ticket.agent.tool.ToolArchiveCipher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolHistoryServiceTest {

    private final InMemoryAgentKvStore kvStore = new InMemoryAgentKvStore();

    private final ToolArchiveRepository repository = mock(ToolArchiveRepository.class);

    private final AiMetrics aiMetrics = mock(AiMetrics.class);

    private final ToolHistoryProperties properties = new ToolHistoryProperties();

    private final ToolArchiveCipher cipher = new ToolArchiveCipher(
            Base64.getEncoder().encodeToString(new byte[32]));

    private ToolHistoryService service;

    @BeforeEach
    void setup() {
        service = new ToolHistoryService(kvStore, repository, cipher, properties,
                new ObjectMapper(), aiMetrics);
    }

    @Test
    @DisplayName("工具结果归档保存脱敏详情和加密原文，详情接口不暴露原文")
    void archivesMaskedAndEncryptedRawResult() {
        String raw = "订单号：ORD-9001-001，手机号：13800138000";
        String masked = "订单号：ORD-9001-001，手机号：[PHONE]";

        service.archive(context("trace-1"), "getOrderDetail", raw, masked);

        ArgumentCaptor<ToolArchiveEntry> captor = ArgumentCaptor.forClass(ToolArchiveEntry.class);
        verify(repository).save(captor.capture());
        ToolArchiveEntry entry = captor.getValue();
        assertThat(entry.handle()).isNotBlank();
        assertThat(entry.maskedPayload()).isEqualTo(masked);
        assertThat(entry.summary()).contains("ORD-9001-001");
        assertThat(entry.encryptedRawPayload()).isNotBlank().doesNotContain("ORD-9001-001");
        assertThat(cipher.decrypt(entry.encryptedRawPayload())).isEqualTo(raw);

        ToolHistoryService.ToolDetail detail = service.detail(1L, "chat", entry.handle()).orElseThrow();
        assertThat(detail.maskedPayload()).isEqualTo(masked);
        assertThat(detail.maskedPayload()).doesNotContain("13800138000");
        assertThat(service.detail(2L, "chat", entry.handle())).isEmpty();
        assertThat(service.detail(1L, "other", entry.handle())).isEmpty();
    }

    @Test
    @DisplayName("历史索引排除当前 trace，仅展示此前轮次的工具摘要")
    void indexExcludesCurrentTraceAndKeepsPreviousTrace() {
        service.archive(context("trace-current"), "createOrder",
                "下单成功：订单号：ORD-1，金额：680.00 元", "下单成功：订单号：ORD-1，金额：680.00 元");
        String current = service.formatIndex(1L, "chat", "trace-current", AssistantType.AGENT);
        assertThat(current).isEmpty();

        service.archive(context("trace-previous"), "getOrderDetail",
                "订单详情：订单号：ORD-2，总金额：100.00 元", "订单详情：订单号：ORD-2，总金额：100.00 元");
        String historical = service.formatIndex(1L, "chat", "trace-new", AssistantType.AGENT);
        assertThat(historical).contains("tool=createOrder", "tool=getOrderDetail", "ORD-1", "ORD-2");
        assertThat(service.formatIndex(1L, "chat", "trace-new", AssistantType.RULE)).isEmpty();
    }

    @Test
    @DisplayName("Redis 不可用时归档失败不抛出，索引回退 MySQL")
    void archiveFailureAndMysqlIndexFallback() {
        when(repository.findRecentByChat(eq(1L), eq("chat"), anyInt())).thenReturn(List.of(
                new ToolArchiveEntry(1L, "handle-1", 1L, "chat", "trace-old", "agent", "getOrderDetail",
                        "success", "订单号：ORD-1", "脱敏详情", null, LocalDateTime.now(),
                        LocalDateTime.now().plusDays(30))));
        kvStore.setAvailable(false);

        service.archive(context("trace-current"), "getOrderDetail", "原文", "脱敏");
        String index = service.formatIndex(1L, "chat", "trace-new", AssistantType.AGENT);

        assertThat(index).contains("handle-1", "getOrderDetail", "ORD-1");
        verify(repository).save(any());
    }

    @Test
    @DisplayName("未配置加密密钥时仍保留脱敏归档，但不保存加密原文")
    void archivesMaskedWithoutKey() {
        ToolHistoryService noKeyService = new ToolHistoryService(kvStore, repository,
                new ToolArchiveCipher(""), properties, new ObjectMapper(), aiMetrics);

        noKeyService.archive(context("trace"), "getOrderDetail", "原文", "脱敏详情");

        ArgumentCaptor<ToolArchiveEntry> captor = ArgumentCaptor.forClass(ToolArchiveEntry.class);
        verify(repository).save(captor.capture());
        assertThat(captor.getValue().encryptedRawPayload()).isNull();
        assertThat(captor.getValue().maskedPayload()).isEqualTo("脱敏详情");
    }

    @Test
    @DisplayName("MySQL 详情回退与过期清理")
    void fallsBackToMysqlAndCleansExpired() {
        ToolArchiveEntry entry = new ToolArchiveEntry(1L, "handle-1", 1L, "chat", "trace-old", "agent",
                "getOrderDetail", "success", "summary", "脱敏详情", "encrypted",
                LocalDateTime.now(), LocalDateTime.now().plusDays(30));
        when(repository.findByHandle("handle-1")).thenReturn(Optional.of(entry));
        when(repository.deleteExpired(any())).thenReturn(2);

        assertThat(service.detail(1L, "chat", "handle-1").orElseThrow().maskedPayload())
                .isEqualTo("脱敏详情");
        assertThat(service.cleanupExpired()).isEqualTo(2);
    }

    private AiCallContext context(String traceId) {
        return new AiCallContext(1L, "chat", traceId, AssistantType.AGENT, "model", 3);
    }
}
