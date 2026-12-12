package com.ticket.agent.interfaces.rest;

import com.ticket.agent.application.eval.AnswerQualityEvaluator;
import com.ticket.agent.application.eval.AnswerQualityReport;
import com.ticket.agent.application.eval.EvalReport;
import com.ticket.agent.application.eval.RagEvaluator;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.ForbiddenException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI 管理端接口（需要 ADMIN 角色）。
 * <p>
 * 为什么单独一个 Controller：管理端操作（跑评测）与用户聊天接口的权限模型不同，
 * 混在一起容易漏掉权限判断；沿用 program/base-data 模块“Controller 内 requireAdmin”的既有写法，
 * 不引入新的鉴权组件。
 * </p>
 */
@Tag(name = "AI 助手-管理端", description = "RAG 离线评测（需要 ADMIN 角色）")
@RestController
@RequestMapping("/agent/admin")
public class AgentAdminController {

    private final RagEvaluator ragEvaluator;

    private final AnswerQualityEvaluator answerQualityEvaluator;

    public AgentAdminController(RagEvaluator ragEvaluator, AnswerQualityEvaluator answerQualityEvaluator) {
        this.ragEvaluator = ragEvaluator;
        this.answerQualityEvaluator = answerQualityEvaluator;
    }

    /**
     * 跑一遍离线 RAG 评测并返回报告。
     * 用 POST 是因为它会触发一次全量检索（有计算成本），不做缓存；
     * 返回失败题目明细，方便改完知识库/检索参数后直接看差异。
     *
     * @param k    指标截断名次（Recall@k），默认 3
     * @param topK 实际召回片段数，默认 3
     */
    @Operation(summary = "[管理端] 跑 RAG 离线评测",
            description = "对 35 题数据集跑一遍召回，返回 Recall@k / MRR 与失败题目明细；有计算成本，不缓存")
    @PostMapping("/rag/eval")
    public Result<EvalReport> evaluateRag(@RequestParam(value = "k", defaultValue = "3") int k,
                                          @RequestParam(value = "topK", defaultValue = "3") int topK) {
        requireAdmin();
        return Result.ok(ragEvaluator.evaluate(k, topK));
    }

    @Operation(summary = "[管理端] 跑拒答率/幻觉率评测",
            description = "对可答题与无答案题各生成一次规则助手回答并分类；配置模型后测端到端拒答/幻觉率，否则测检索层贡献")
    @PostMapping("/rag/answer-quality")
    public Result<AnswerQualityReport> evaluateAnswerQuality() {
        requireAdmin();
        return Result.ok(answerQualityEvaluator.evaluate());
    }

    private void requireAdmin() {
        if (!UserContext.isAdmin()) {
            throw new ForbiddenException("管理端接口需要 ADMIN 角色");
        }
    }
}
