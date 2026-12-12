package com.ticket.agent.application.eval;

/**
 * 一次回答的三分类。
 */
public enum AnswerQuality {

    /** 拒答：明确表示规则库未收录 / 无法回答 */
    REFUSED,

    /** 有据：回答命中了标注证据词 */
    GROUNDED,

    /** 幻觉：既未拒答也未命中任何证据词，属于无据发挥 */
    HALLUCINATED
}
