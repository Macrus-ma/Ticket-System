package com.ticket.agent.application;

import com.ticket.agent.domain.model.ChatMessage;

import java.util.List;

/**
 * 规则答案缓存资格：只接受首轮、未被历史改写的公共规则问题。
 * 多轮追问即使原始文本相同，检索上下文也可能不同，跨用户共享缓存时直接跳过最安全。
 */
public final class RuleAnswerCachePolicy {

    private RuleAnswerCachePolicy() {
    }

    public static boolean isEligible(List<ChatMessage> history, String originalMessage, String effectiveQuery) {
        return (history == null || history.isEmpty())
                && originalMessage != null
                && originalMessage.equals(effectiveQuery);
    }
}
