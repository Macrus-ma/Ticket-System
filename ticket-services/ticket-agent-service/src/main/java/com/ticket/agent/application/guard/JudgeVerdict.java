package com.ticket.agent.application.guard;

/**
 * 生成后模型裁判三态。只有 UNSUPPORTED 拒答；PARTIAL 保留原回答并追加降级提示。
 */
public enum JudgeVerdict {
    SUPPORTED,
    PARTIAL,
    UNSUPPORTED
}
