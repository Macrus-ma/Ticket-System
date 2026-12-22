package com.ticket.agent.enums;

/**
 * 回答证据校验的生效模式：关闭校验、影子观察（只记录不拦截）、强制执行（按裁判结论拦截或降级）。
 */
public enum EvidenceCheckMode {

    OFF,
    SHADOW,
    ENFORCE
}
