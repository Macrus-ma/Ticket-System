package com.ticket.agent.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.entity.KnowledgeChunk;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** 保持确认、正文、引用和结束事件的 SSE 协议，统一处理客户端断开。 */
@Component
@RequiredArgsConstructor
class ChatEventSender {

    private static final Logger log = LoggerFactory.getLogger(ChatEventSender.class);

    private final ObjectMapper objectMapper;

    void sendConfirmationEvent(SseEmitter emitter, Map<String, Object> payload) {
        try {
            String json = objectMapper.writeValueAsString(payload);
            emitter.send(SseEmitter.event().name("confirmation").data(json));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 确认事件发送失败，客户端可能已断开");
        }
    }

    /** 引用来源作为独立 message 事件追加，保持原 SSE 事件名与顺序协议不变 */
    void sendCitation(SseEmitter emitter, List<KnowledgeChunk> chunks) {
        String citationBlock = CitationFormatter.citationBlock(chunks);
        if (!citationBlock.isEmpty()) {
            sendMessage(emitter, citationBlock);
        }
    }

    void sendMessage(SseEmitter emitter, String text) {
        try {
            emitter.send(SseEmitter.event().name("message").data(text));
        } catch (IOException | IllegalStateException e) {
            // 客户端断开或超时后推送会失败（IOException/IllegalStateException），忽略即可，模型输出仍会正常落库
            log.debug("SSE 推送失败，客户端可能已断开");
        }
    }

    /** 仅反馈处理阶段，不承载答案内容；旧客户端会忽略未知事件。 */
    void sendProgress(SseEmitter emitter, String stage, String label) {
        try {
            String json = objectMapper.writeValueAsString(Map.of("stage", stage, "label", label));
            emitter.send(SseEmitter.event().name("progress").data(json));
        } catch (IOException | IllegalStateException e) {
            log.debug("SSE 进度事件发送失败，客户端可能已断开");
        }
    }

    void sendDone(SseEmitter emitter, String chatId, String traceId) {
        try {
            emitter.send(SseEmitter.event().name("done").data(Map.of(
                    "chatId", chatId == null ? "" : chatId,
                    "traceId", traceId == null ? "" : traceId)));
        } catch (IOException | IllegalStateException e) {
            // 客户端断开或超时后推送会失败，忽略即可；done 事件是流式协议终点，仍要尝试补发 complete
            log.debug("SSE 结束事件发送失败，客户端可能已断开");
        } finally {
            emitter.complete();
        }
    }
}
