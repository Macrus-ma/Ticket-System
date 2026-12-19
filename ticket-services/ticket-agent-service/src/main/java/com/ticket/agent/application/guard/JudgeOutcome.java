package com.ticket.agent.application.guard;

/**
 * 一次裁判结论。
 *
 * @param judged    是否真正发起了裁判模型调用（无证据/关闭裁判时为 false）
 * @param judgeModel 实际使用的裁判模型 id；未调用时为空串
 * @param reason     SUPPORTED/PARTIAL/UNSUPPORTED 的原因或失败码，便于 trace
 */
public record JudgeOutcome(JudgeVerdict verdict, boolean judged, String judgeModel, String reason) {

    public JudgeOutcome {
        judgeModel = judgeModel == null ? "" : judgeModel;
        reason = reason == null ? "" : reason;
    }

    public static JudgeOutcome skipped(String reason) {
        return new JudgeOutcome(JudgeVerdict.SUPPORTED, false, "", reason);
    }
}
