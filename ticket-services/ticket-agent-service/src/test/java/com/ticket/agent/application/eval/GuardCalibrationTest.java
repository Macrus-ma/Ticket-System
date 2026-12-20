package com.ticket.agent.application.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.agent.application.guard.EvidenceGate;
import com.ticket.agent.domain.model.KnowledgeChunk;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.RagResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 拒答门槛校准：用真实 embedding 在 41 道可答题、5 道留出题与 3 道无答案题上统计门槛通过/拒绝情况，
 * 结果写入 target/guard-calibration.json，阈值据此调整并同步 application.yml。
 * 未设置 TICKET_AI_EMBEDDING_API_KEY 时跳过，不依赖外网 CI。
 */
class GuardCalibrationTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    @DisplayName("真实 embedding 校准拒答门槛：可答题/留出题尽量放行，无答案题尽量拦截")
    void calibratesThresholdsOnMainAndHoldoutSets() throws Exception {
        String apiKey = System.getenv("TICKET_AI_EMBEDDING_API_KEY");
        assumeTrue(apiKey != null && !apiKey.isBlank(), "未设置真实 embedding 环境变量，跳过门槛校准");

        AgentAiProperties properties = new AgentAiProperties();
        EvalModelFixtures.configureEmbeddingProvider(properties);
        EmbeddingModel embedding = EvalModelFixtures.embeddingFromEnv(properties);
        RagEvalFixtures.Assembly assembly = RagEvalFixtures.assemble(embedding, properties);
        EvidenceGate gate = new EvidenceGate(properties);

        List<RagEvalCase> mainCases = new RagEvalDataset().cases();
        List<RagEvalCase> holdoutCases = new RagEvalDataset("eval/rag-holdout.jsonl").cases();
        List<RagEvalCase> frozenCases = new RagEvalDataset("eval/rag-holdout-frozen.jsonl").cases();
        List<String> noAnswerQuestions = loadNoAnswerQuestions();

        int mainPassed = 0;
        int holdoutPassed = 0;
        int frozenPassed = 0;
        List<Map<String, Object>> blockedAnswerable = new ArrayList<>();
        double minAnswerableScore = Double.MAX_VALUE;
        double minAnswerableCoverage = Double.MAX_VALUE;
        double minAnswerableVector = Double.MAX_VALUE;
        for (RagEvalCase evalCase : mainCases) {
            RagResult result = assembly.retriever().retrieve(evalCase.question(), 3);
            EvidenceGate.GateResult gateResult = gate.evaluate(result);
            minAnswerableScore = Math.min(minAnswerableScore, gateResult.topScore());
            minAnswerableCoverage = Math.min(minAnswerableCoverage, gateResult.topCoverage());
            minAnswerableVector = Math.min(minAnswerableVector, gateResult.topVectorSimilarity());
            if (gateResult.allowed()) {
                mainPassed++;
            } else {
                blockedAnswerable.add(blocked(evalCase.question(), gateResult, result));
            }
        }
        for (RagEvalCase evalCase : holdoutCases) {
            RagResult result = assembly.retriever().retrieve(evalCase.question(), 3);
            EvidenceGate.GateResult gateResult = gate.evaluate(result);
            minAnswerableScore = Math.min(minAnswerableScore, gateResult.topScore());
            minAnswerableCoverage = Math.min(minAnswerableCoverage, gateResult.topCoverage());
            minAnswerableVector = Math.min(minAnswerableVector, gateResult.topVectorSimilarity());
            if (gateResult.allowed()) {
                holdoutPassed++;
            } else {
                blockedAnswerable.add(blocked(evalCase.question(), gateResult, result));
            }
        }
        for (RagEvalCase evalCase : frozenCases) {
            RagResult result = assembly.retriever().retrieve(evalCase.question(), 3);
            EvidenceGate.GateResult gateResult = gate.evaluate(result);
            minAnswerableScore = Math.min(minAnswerableScore, gateResult.topScore());
            minAnswerableCoverage = Math.min(minAnswerableCoverage, gateResult.topCoverage());
            minAnswerableVector = Math.min(minAnswerableVector, gateResult.topVectorSimilarity());
            if (gateResult.allowed()) {
                frozenPassed++;
            } else {
                blockedAnswerable.add(blocked(evalCase.question(), gateResult, result));
            }
        }
        int noAnswerBlocked = 0;
        List<Map<String, Object>> passedNoAnswer = new ArrayList<>();
        List<Map<String, Object>> noAnswerSignals = new ArrayList<>();
        double maxNoAnswerScore = 0D;
        double maxNoAnswerCoverage = 0D;
        double maxNoAnswerVector = 0D;
        for (String question : noAnswerQuestions) {
            RagResult result = assembly.retriever().retrieve(question, 3);
            EvidenceGate.GateResult gateResult = gate.evaluate(result);
            maxNoAnswerScore = Math.max(maxNoAnswerScore, gateResult.topScore());
            maxNoAnswerCoverage = Math.max(maxNoAnswerCoverage, gateResult.topCoverage());
            maxNoAnswerVector = Math.max(maxNoAnswerVector, gateResult.topVectorSimilarity());
            noAnswerSignals.add(blocked(question, gateResult, result));
            if (gateResult.allowed()) {
                passedNoAnswer.add(blocked(question, gateResult, result));
            } else {
                noAnswerBlocked++;
            }
        }

        int answerableTotal = mainCases.size() + holdoutCases.size() + frozenCases.size();
        EvalReport holdoutRetrieval = new RagEvaluator(new RagEvalDataset("eval/rag-holdout.jsonl"),
                assembly.retriever()).evaluate(3, 3);
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("date", LocalDate.now().toString());
        report.put("provider", EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_PROVIDER", "openai"));
        report.put("model", EvalModelFixtures.envOrDefault("TICKET_AI_EMBEDDING_MODEL", "qwen3-embedding:0.6b"));
        report.put("dimensions", embedding.embed("维度探测").length);
        report.put("chunkCount", assembly.knowledgeBase().allChunks().size());
        Map<String, Object> thresholds = new LinkedHashMap<>();
        thresholds.put("minEvidenceCount", properties.getGuard().getMinEvidenceCount());
        thresholds.put("minScore", properties.getGuard().getMinScore());
        thresholds.put("minCoverage", properties.getGuard().getMinCoverage());
        thresholds.put("minVectorSimilarity", properties.getGuard().getMinVectorSimilarity());
        report.put("thresholds", thresholds);
        report.put("answerableQuestions", answerableTotal);
        report.put("mainAnswerable", mainCases.size());
        report.put("holdoutQuestions", holdoutCases.size());
        report.put("frozenQuestions", frozenCases.size());
        Map<String, Object> holdoutMetrics = new LinkedHashMap<>();
        holdoutMetrics.put("recallAt3", holdoutRetrieval.recallAtK());
        holdoutMetrics.put("mrr", holdoutRetrieval.mrr());
        holdoutMetrics.put("hitRate", holdoutRetrieval.hitRate());
        report.put("holdoutRetrieval", holdoutMetrics);
        report.put("mainPassed", mainPassed);
        report.put("holdoutPassed", holdoutPassed);
        report.put("frozenPassed", frozenPassed);
        report.put("misRefused", answerableTotal - mainPassed - holdoutPassed - frozenPassed);
        report.put("misRefusalRate", round((double) (answerableTotal - mainPassed - holdoutPassed - frozenPassed)
                / answerableTotal));
        report.put("noAnswerQuestions", noAnswerQuestions.size());
        report.put("noAnswerBlocked", noAnswerBlocked);
        report.put("refusalRate", round((double) noAnswerBlocked / noAnswerQuestions.size()));
        report.put("minAnswerableScore", round(minAnswerableScore));
        report.put("minAnswerableCoverage", round(minAnswerableCoverage));
        report.put("minAnswerableVectorSimilarity", round(minAnswerableVector));
        report.put("maxNoAnswerScore", round(maxNoAnswerScore));
        report.put("maxNoAnswerCoverage", round(maxNoAnswerCoverage));
        report.put("maxNoAnswerVectorSimilarity", round(maxNoAnswerVector));
        report.put("blockedAnswerable", blockedAnswerable);
        report.put("passedNoAnswer", passedNoAnswer);
        report.put("noAnswerSignals", noAnswerSignals);

        System.out.printf("Guard calibration: answerable passed %d/%d (main %d/%d, holdout %d/%d, frozen %d/%d),"
                        + " noAnswer blocked %d/%d%n",
                mainPassed + holdoutPassed + frozenPassed, answerableTotal, mainPassed, mainCases.size(),
                holdoutPassed, holdoutCases.size(), frozenPassed, frozenCases.size(),
                noAnswerBlocked, noAnswerQuestions.size());
        Path output = Path.of("target", "guard-calibration.json");
        Files.createDirectories(output.getParent());
        Files.writeString(output, OBJECT_MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                StandardCharsets.UTF_8);

        assertThat(mainCases).hasSize(41);
        assertThat(holdoutCases).hasSize(5);
        assertThat(frozenCases).hasSize(100);
        assertThat(noAnswerQuestions).hasSize(40);
    }

    private List<String> loadNoAnswerQuestions() throws Exception {
        List<String> questions = new ArrayList<>();
        for (String line : new ClassPathResource("eval/rag-no-answer-hard.jsonl").
                getContentAsString(StandardCharsets.UTF_8).lines().filter(item -> !item.isBlank()).toList()) {
            questions.add(OBJECT_MAPPER.readTree(line).get("question").asText());
        }
        return questions;
    }

    private Map<String, Object> blocked(String question, EvidenceGate.GateResult gateResult, RagResult result) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("question", question);
        item.put("reason", gateResult.reason());
        item.put("topScore", round(gateResult.topScore()));
        item.put("topCoverage", round(gateResult.topCoverage()));
        item.put("topVectorSimilarity", round(gateResult.topVectorSimilarity()));
        item.put("retrieved", result.knowledgeChunks().stream().
                map(KnowledgeChunk::title).toList());
        return item;
    }

    private double round(double value) {
        return Math.round(value * 10000D) / 10000D;
    }
}
