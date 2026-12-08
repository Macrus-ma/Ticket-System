package com.ticket.agent.interfaces.dto;

/**
 * 意图识别结果。intent 取值：QUERY_PROGRAM/BUY_TICKET/CHECK_ORDER/REFUND/CONSULT/OTHER。
 */
public record IntentResponse(String intent, double confidence) {
}
