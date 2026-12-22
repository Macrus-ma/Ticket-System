package com.ticket.agent.ai;

/** 工具结果脱敏边界观察者：raw 不向模型输出，仅用于加密归档。 */
@FunctionalInterface
public interface ToolResultObserver {

    void observe(String toolName, String rawResult, String maskedResult);
}
