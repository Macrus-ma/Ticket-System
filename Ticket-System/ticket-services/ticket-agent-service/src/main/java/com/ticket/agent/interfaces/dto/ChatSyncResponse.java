package com.ticket.agent.interfaces.dto;

import java.util.List;

/**
 * 非流式聊天响应，便于接口测试与前端兜底重试。
 * <p>
 * {@code sources} 是规则助手的引用来源（形如「退票时间与手续费（refund-rules.md）」）：
 * 前端可以忽略，但接口测试和排障时能直接看到答案依据了哪些规则片段。
 * </p>
 */
public record ChatSyncResponse(String chatId, String answer, List<String> sources) {

    public ChatSyncResponse {
        sources = sources == null ? List.of() : List.copyOf(sources);
    }
}
