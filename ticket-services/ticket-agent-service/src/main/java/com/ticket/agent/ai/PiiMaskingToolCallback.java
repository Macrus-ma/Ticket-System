package com.ticket.agent.ai;

import com.ticket.agent.pii.PiiMaskingContext;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 工具回调的 PII 双向适配：模型看到的工具参数/结果都是占位符，真正执行工具前还原，结果回传模型前再脱敏。
 * 这样日志查询、订单查询等工具返回的手机号/证件号也不会泄露给第三方模型。
 */
public final class PiiMaskingToolCallback implements ToolCallback {

    private static final Logger log = LoggerFactory.getLogger(PiiMaskingToolCallback.class);

    private final ToolCallback delegate;

    private final PiiMaskingContext pii;

    private final ToolResultObserver observer;

    public PiiMaskingToolCallback(ToolCallback delegate, PiiMaskingContext pii) {
        this(delegate, pii, null);
    }

    public PiiMaskingToolCallback(ToolCallback delegate, PiiMaskingContext pii, ToolResultObserver observer) {
        this.delegate = delegate;
        this.pii = pii;
        this.observer = observer;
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
        String masked = pii.mask(result);
        if (observer != null) {
            try {
                observer.observe(delegate.getToolDefinition().name(), result, masked);
            } catch (RuntimeException e) {
                log.warn("工具结果观察者处理失败，忽略并继续返回脱敏结果", e);
            }
        }
        return masked;
    }
}
