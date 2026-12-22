package com.ticket.agent.guard;

import com.ticket.agent.ai.AiCallContext;
import com.ticket.agent.ai.ToolObservation;
import com.ticket.agent.entity.KnowledgeChunk;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 回答证据一致性检查（纯逻辑、确定性规则）。
 * <p>
 * 用于拦截两类明确矛盾：写工具失败或结果未知却声称操作成功；回答引用了本轮证据中不存在的片段、标题或来源文件。
 * 不调用模型、不修改上下文、不强制回答必须带引用；仅在有本轮证据时生效，无证据由上层决定是否跳过。
 * </p>
 */
@Component
public class EvidenceConsistencyChecker {

    private static final String REASON_PASS = "PASS";

    private static final String REASON_NO_EVIDENCE = "NO_EVIDENCE";

    private static final String REASON_CITATION_UNKNOWN = "EVIDENCE_CITATION_UNKNOWN";

    private static final String REASON_CITATION_TITLE_MISMATCH = "EVIDENCE_CITATION_TITLE_MISMATCH";

    private static final String REASON_CITATION_SOURCE_UNKNOWN = "EVIDENCE_CITATION_SOURCE_UNKNOWN";

    private static final String TOOL_FAILURE_PREFIX = "EVIDENCE_TOOL_FAILURE:";

    private static final String TOOL_RESULT_UNKNOWN_PREFIX = "EVIDENCE_TOOL_RESULT_UNKNOWN:";

    /** 只有写操作工具的结果需要与成功声明交叉校验，读工具不作为本规则的目标 */
    private static final Map<String, List<String>> TOOL_SUCCESS_CLAIMS = Map.of(
            "createOrder", List.of("下单成功", "成功下单", "订单已创建", "订单已确认", "订单创建成功",
                    "已成功下单", "已成功创建订单"),
            "refundTicket", List.of("退票成功", "成功退票", "退票申请已提交", "已提交退票申请", "退票已提交",
                    "已成功退票", "退票已完成", "已提交退票"),
            "changeTicket", List.of("改签成功", "成功改签", "改签申请已提交", "已提交改签申请", "改签已提交",
                    "已改签", "已成功改签", "改签已完成")
    );

    /** 紧邻成功声明前的否定词，命中时视为否定陈述而非成功声明 */
    private static final List<String> NEGATION_PREFIXES = List.of(
            "未", "没", "没有", "无法", "未能", "不能", "并未", "尚未", "不是", "并非", "拒绝", "不支持", "不可", "不会",
            "不要"
    );

    private static final int NEGATION_LOOKBACK_LENGTH = 4;

    private static final Pattern SEGMENT_CITATION_PATTERN = Pattern.compile("【片段\\s*(\\d+)\\s*(?:[:：]([^】]*))?】");

    private static final Pattern TITLE_CITATION_PATTERN = Pattern.compile("《([^》]*)》");

    /**
     * 文件名引用：要求扩展名后不是字母数字，前面不能是路径/URL/查询串字符，避免把 URL 片段当成来源引用。
     */
    private static final Pattern SOURCE_CITATION_PATTERN = Pattern.compile(
            "(?<![A-Za-z0-9_./=&?#])([\\p{IsHan}A-Za-z0-9_-]+(?:\\.[\\p{IsHan}A-Za-z0-9_-]+)*"
                    + "\\.(?:md|txt|pdf|docx))(?![A-Za-z0-9_])",
            Pattern.CASE_INSENSITIVE);

    /**
     * 检查回答与本轮证据是否一致。
     * <p>
     * 没有任何本轮证据（检索片段与工具证据都为空）时返回 {@link Status#NOT_APPLICABLE}；
     * 有证据时先检查写工具失败/结果未知下的成功声明，再检查显式引用，返回第一个违规。
     * </p>
     *
     * @param context 本轮模型调用上下文，可为 null
     * @param answer  模型生成的回答，可为 null
     * @param chunks  本轮检索片段，可为 null
     */
    public CheckResult check(AiCallContext context, String answer, List<KnowledgeChunk> chunks) {
        List<KnowledgeChunk> usableChunks = chunks == null ? List.of() : chunks;
        List<String> toolEvidence = context == null ? null : context.toolEvidence();
        boolean hasChunkEvidence = usableChunks.stream().anyMatch(Objects::nonNull);
        boolean hasToolEvidence = toolEvidence != null && toolEvidence.stream().anyMatch(StringUtils::hasText);
        if (!hasChunkEvidence && !hasToolEvidence) {
            return CheckResult.notApplicable();
        }
        String text = answer == null ? "" : answer;

        Optional<String> toolViolation = findToolClaimViolation(context, text);
        if (toolViolation.isPresent()) {
            return CheckResult.violation(toolViolation.get());
        }
        return checkCitations(text, usableChunks);
    }

    private Optional<String> findToolClaimViolation(AiCallContext context, String answer) {
        if (context == null || !StringUtils.hasText(answer)) {
            return Optional.empty();
        }
        List<ToolObservation> observations = context.toolObservations();
        if (observations == null) {
            return Optional.empty();
        }
        for (ToolObservation observation : observations) {
            if (observation == null) {
                continue;
            }
            List<String> successClaims = TOOL_SUCCESS_CLAIMS.get(observation.toolName());
            ToolObservation.Outcome outcome = observation.outcome();
            if (successClaims == null || outcome == null || outcome == ToolObservation.Outcome.SUCCESS) {
                continue;
            }
            if (!containsAffirmedSuccessClaim(answer, successClaims)) {
                continue;
            }
            String reason = outcome == ToolObservation.Outcome.UNKNOWN
                    ? TOOL_RESULT_UNKNOWN_PREFIX + observation.toolName()
                    : TOOL_FAILURE_PREFIX + observation.toolName();
            return Optional.of(reason);
        }
        return Optional.empty();
    }

    private boolean containsAffirmedSuccessClaim(String answer, List<String> successClaims) {
        for (String successClaim : successClaims) {
            int searchFrom = 0;
            while (searchFrom < answer.length()) {
                int index = answer.indexOf(successClaim, searchFrom);
                if (index < 0) {
                    break;
                }
                if (!hasNegationPrefix(answer, index)) {
                    return true;
                }
                searchFrom = index + successClaim.length();
            }
        }
        return false;
    }

    private boolean hasNegationPrefix(String answer, int claimStart) {
        String prefix = answer.substring(Math.max(0, claimStart - NEGATION_LOOKBACK_LENGTH), claimStart);
        for (String negation : NEGATION_PREFIXES) {
            if (prefix.endsWith(negation)) {
                return true;
            }
        }
        return false;
    }

    private CheckResult checkCitations(String answer, List<KnowledgeChunk> chunks) {
        Optional<String> segmentViolation = findSegmentCitationViolation(answer, chunks);
        if (segmentViolation.isPresent()) {
            return CheckResult.violation(segmentViolation.get());
        }
        Optional<String> titleViolation = findTitleCitationViolation(answer, chunks);
        if (titleViolation.isPresent()) {
            return CheckResult.violation(titleViolation.get());
        }
        Optional<String> sourceViolation = findSourceCitationViolation(answer, chunks);
        if (sourceViolation.isPresent()) {
            return CheckResult.violation(sourceViolation.get());
        }
        return CheckResult.pass();
    }

    private Optional<String> findSegmentCitationViolation(String answer, List<KnowledgeChunk> chunks) {
        Matcher matcher = SEGMENT_CITATION_PATTERN.matcher(answer);
        while (matcher.find()) {
            int segmentNumber;
            try {
                segmentNumber = Integer.parseInt(matcher.group(1));
            } catch (NumberFormatException e) {
                return Optional.of(REASON_CITATION_UNKNOWN);
            }
            if (segmentNumber < 1 || segmentNumber > chunks.size()) {
                return Optional.of(REASON_CITATION_UNKNOWN);
            }
            String citedTitle = matcher.group(2);
            if (citedTitle == null) {
                continue;
            }
            KnowledgeChunk chunk = chunks.get(segmentNumber - 1);
            String expectedTitle = chunk == null || chunk.title() == null ? "" : chunk.title().trim();
            if (!expectedTitle.equals(citedTitle.trim())) {
                return Optional.of(REASON_CITATION_TITLE_MISMATCH);
            }
        }
        return Optional.empty();
    }

    private Optional<String> findTitleCitationViolation(String answer, List<KnowledgeChunk> chunks) {
        Set<String> knownTitles = chunks.stream().
                filter(Objects::nonNull).
                map(KnowledgeChunk::title).
                filter(Objects::nonNull).
                map(String::trim).
                collect(Collectors.toSet());
        Matcher matcher = TITLE_CITATION_PATTERN.matcher(answer);
        while (matcher.find()) {
            String citedTitle = matcher.group(1).trim();
            if (!knownTitles.contains(citedTitle)) {
                return Optional.of(REASON_CITATION_TITLE_MISMATCH);
            }
        }
        return Optional.empty();
    }

    private Optional<String> findSourceCitationViolation(String answer, List<KnowledgeChunk> chunks) {
        Set<String> knownSources = chunks.stream().
                filter(Objects::nonNull).
                map(KnowledgeChunk::source).
                filter(Objects::nonNull).
                map(String::trim).
                collect(Collectors.toSet());
        Matcher matcher = SOURCE_CITATION_PATTERN.matcher(answer);
        while (matcher.find()) {
            String citedSource = matcher.group(1).trim();
            if (!knownSources.contains(citedSource)) {
                return Optional.of(REASON_CITATION_SOURCE_UNKNOWN);
            }
        }
        return Optional.empty();
    }

    public enum Status {
        PASS,
        VIOLATION,
        NOT_APPLICABLE
    }

    public record CheckResult(Status status, String reason) {

        public static CheckResult pass() {
            return new CheckResult(Status.PASS, REASON_PASS);
        }

        public static CheckResult violation(String reason) {
            return new CheckResult(Status.VIOLATION, reason);
        }

        public static CheckResult notApplicable() {
            return new CheckResult(Status.NOT_APPLICABLE, REASON_NO_EVIDENCE);
        }
    }
}
