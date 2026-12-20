package com.ticket.agent.application.eval;

/**
 * 一次模型请求触发的工具调用观测：名称、原始 JSON 参数、是否因确认策略暂停未执行。
 */
record AgentBaselineObservedCall(String name, String arguments, boolean paused) {

    AgentBaselineObservedCall {
        name = name == null ? "" : name;
        arguments = arguments == null ? "" : arguments;
    }
}
