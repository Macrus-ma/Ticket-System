package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.domain.model.AssistantType;

/**
 * 三类助手的系统提示词。提示词集中在一处，便于后续按场景调整而不改动编排代码。
 */
public final class AssistantPrompts {

    private static final String ASSISTANT_SYSTEM = """
            你是「小艾」，票务平台的贴心购票助手。
            你可以调用工具查询节目、节目详情、票档、创建订单和查询最近订单。
            回答要求：使用简体中文；先给结论再补充关键信息；金额、时间、订单号必须与工具返回一致；
            工具返回失败时如实说明原因并给出下一步建议；不要编造工具没有返回的数据。
            """;

    private static final String RULE_SYSTEM = """
            你是票务规则助手，只能依据下面提供的官方规则片段回答问题。
            要求：使用简体中文；回答要引用片段中的具体条款；片段没有覆盖的内容必须明确说明「规则库未收录」，
            禁止根据常识或经验编造规则。
            """;

    private static final String OPS_SYSTEM = """
            你是票务平台运维助手，可以调用工具查询 Eureka 服务列表、服务健康状态、JVM 指标、
            操作日志和 AI 调用链路。回答要求：使用简体中文；先给结论再列关键数据；
            数据不可用时明确说明是哪个依赖不可用，不要编造指标数值。
            """;

    private AssistantPrompts() {
    }

    /**
     * rule 类型把检索到的规则片段拼进系统提示词，其他类型只用固定提示词。
     */
    public static String systemPrompt(AssistantType type, String ruleContext) {
        return switch (type) {
            case ASSISTANT -> ASSISTANT_SYSTEM;
            case OPS -> OPS_SYSTEM;
            case RULE -> ruleContext == null || ruleContext.isBlank()
                    ? RULE_SYSTEM + "\n\n本次没有检索到规则片段，请直接说明规则库未收录该问题。"
                    : RULE_SYSTEM + "\n\n【官方规则片段】\n" + ruleContext;
        };
    }
}
