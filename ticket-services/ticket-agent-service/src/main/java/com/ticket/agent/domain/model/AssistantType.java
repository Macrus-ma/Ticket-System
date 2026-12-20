package com.ticket.agent.domain.model;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;

import java.util.Locale;

/**
 * 助手类型决定系统提示词、可用工具与降级策略：assistant 走 Function Calling，rule 走 RAG，ops 走运维工具，
 * agent 走统一入口（只读工具 + RAG，可选写工具需确认）。
 */
public enum AssistantType {

    ASSISTANT("assistant"),
    RULE("rule"),
    OPS("ops"),
    AGENT("agent");

    private final String code;

    AssistantType(String code) {
        this.code = code;
    }

    public String getCode() {
        return code;
    }

    /**
     * 未传 type 时默认贴心助手，保证前端旧调用兼容。
     */
    public static AssistantType fromCode(String code) {
        if (code == null || code.isBlank()) {
            return ASSISTANT;
        }
        String normalized = code.trim().toLowerCase(Locale.ROOT);
        for (AssistantType type : values()) {
            if (type.code.equals(normalized)) {
                return type;
            }
        }
        throw new BusinessException(ResultCode.PARAM_INVALID,
                "不支持的助手类型：" + code + "，仅支持 assistant/rule/ops/agent");
    }
}
