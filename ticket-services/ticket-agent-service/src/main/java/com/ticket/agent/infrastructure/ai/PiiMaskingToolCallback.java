package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.application.pii.PiiMaskingContext;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

/**
 * 工具回调的 PII 双向适配：模型看到的工具参数/结果都是占位符，真正执行工具前还原，结果回传模型前再脱敏。
 * 这样日志查询、订单查询等工具返回的手机号/证件号也不会泄露给第三方模型。
 */
public final class PiiMaskingToolCallback implements ToolCallback {

    private final ToolCallback delegate;

    private final PiiMaskingContext pii;

    public PiiMaskingToolCallback(ToolCallback delegate, PiiMaskingContext pii) {
        this.delegate = delegate;
        this.pii = pii;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return maskResult(delegate.call(pii.restore(toolInput)));
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        return maskResult(delegate.call(pii.restore(toolInput), toolContext));
    }

    private String maskResult(String result) {
        return pii.mask(result);
    }
}
