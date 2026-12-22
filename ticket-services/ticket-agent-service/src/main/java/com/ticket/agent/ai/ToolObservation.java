package com.ticket.agent.ai;

/**
 * 一次工具调用返回的保守结构化观测：执行结果状态以及文本中可确认的订单号、金额、票码。
 * <p>
 * 字段均允许为空字符串，表示工具返回文本中没有可确认的值；构造时统一把 null 规范为空字符串，
 * 避免调用方判定一致性的逻辑分散处理空值。金额保留工具返回的原始数字字符串，不做数值换算。
 * </p>
 */
public record ToolObservation(String toolName, Outcome outcome, String orderNumber, String amount, String ticketCode) {

    public ToolObservation {
        toolName = toolName == null ? "" : toolName;
        outcome = outcome == null ? Outcome.UNKNOWN : outcome;
        orderNumber = orderNumber == null ? "" : orderNumber;
        amount = amount == null ? "" : amount;
        ticketCode = ticketCode == null ? "" : ticketCode;
    }

    /**
     * 工具执行结果分类：按返回文本判断成功、失败或结果无法确认。
     */
    public enum Outcome {
        SUCCESS,
        FAILURE,
        UNKNOWN
    }
}
