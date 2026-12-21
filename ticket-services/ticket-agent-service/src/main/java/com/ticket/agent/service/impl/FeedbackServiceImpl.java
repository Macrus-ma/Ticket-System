package com.ticket.agent.service.impl;

import com.ticket.agent.dto.FeedbackRequest;
import com.ticket.agent.entity.AiFeedback;
import com.ticket.agent.entity.AiTrace;
import com.ticket.agent.entity.ChatMessage;
import com.ticket.agent.entity.OperationLog;
import com.ticket.agent.rag.KnowledgeVersionManager;
import com.ticket.agent.repository.AiFeedbackRepository;
import com.ticket.agent.repository.AiTraceRepository;
import com.ticket.agent.repository.ChatMessageRepository;
import com.ticket.agent.repository.ChatSessionRepository;
import com.ticket.agent.repository.OperationLogRepository;
import com.ticket.agent.service.FeedbackService;
import com.ticket.agent.vo.FeedbackCandidateResponse;
import com.ticket.agent.vo.FeedbackResponse;
import com.ticket.agent.vo.MessageResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 回答反馈用例：校验会话归属与评分，补齐链路/知识版本/工具轨迹快照，并提供反馈列表与候选样本导出。
 * 知识版本与工具轨迹是旁路上下文，读取失败只降级为空，不阻断反馈提交；任何日志都不记录用户输入内容。
 */
@Service
@RequiredArgsConstructor
public class FeedbackServiceImpl implements FeedbackService {

    private static final Logger log = LoggerFactory.getLogger(FeedbackServiceImpl.class);

    private static final int DEFAULT_LIMIT = 20;

    private static final int MAX_LIMIT = 100;

    private static final int RECENT_MESSAGE_LIMIT = 6;

    private static final int TOOL_TRACE_LOG_LIMIT = 50;

    private static final int MAX_TRACE_ID_LENGTH = 64;

    private static final int MAX_COMMENT_LENGTH = 500;

    private static final int RATING_USEFUL = 1;

    private static final int RATING_USELESS = -1;

    private final AiFeedbackRepository aiFeedbackRepository;

    private final ChatSessionRepository chatSessionRepository;

    private final ChatMessageRepository chatMessageRepository;

    private final AiTraceRepository aiTraceRepository;

    private final OperationLogRepository operationLogRepository;

    private final KnowledgeVersionManager knowledgeVersionManager;

    /** 提交反馈：只允许当前用户对自己的会话反馈，评分只接受 1 或 -1。 */
    @Override
    public FeedbackResponse submit(Long userId, FeedbackRequest request) {
        validateSubmission(request);
        String chatId = request.chatId().trim();
        requireOwnedSession(chatId, userId);
        String traceId = resolveTraceId(request.traceId(), chatId, userId);
        AiFeedback feedback = new AiFeedback(
                SnowflakeIdGenerator.getInstance().nextId(),
                traceId,
                chatId,
                userId,
                request.rating(),
                currentKnowledgeVersion(),
                collectToolTrace(traceId),
                normalizeComment(request.comment()),
                LocalDateTime.now());
        aiFeedbackRepository.save(feedback);
        return toFeedbackResponse(feedback);
    }

    /** 当前用户反馈列表，按时间倒序。 */
    @Override
    public List<FeedbackResponse> list(Long userId, Integer limit) {
        return aiFeedbackRepository.listByUser(userId, safeLimit(limit)).stream().
                map(this::toFeedbackResponse).
                toList();
    }

    /** 导出候选样本：普通用户仅导出自己的反馈，管理员可导出全量最近反馈。 */
    @Override
    public List<FeedbackCandidateResponse> listCandidates(Long userId, boolean includeAllUsers, Integer limit) {
        int safeLimit = safeLimit(limit);
        List<AiFeedback> feedbacks = includeAllUsers
                ? aiFeedbackRepository.listLatest(safeLimit)
                : aiFeedbackRepository.listByUser(userId, safeLimit);
        return feedbacks.stream().map(this::toCandidateResponse).toList();
    }

    private void validateSubmission(FeedbackRequest request) {
        if (request.chatId() == null || request.chatId().isBlank()) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "会话标识不能为空");
        }
        if (request.rating() == null
                || (request.rating() != RATING_USEFUL && request.rating() != RATING_USELESS)) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "评分只能为 1（有用）或 -1（没用）");
        }
        if (request.comment() != null && request.comment().trim().length() > MAX_COMMENT_LENGTH) {
            throw new BusinessException(ResultCode.PARAM_INVALID, "反馈备注不能超过 500 字");
        }
    }

    private void requireOwnedSession(String chatId, Long userId) {
        chatSessionRepository.findByChatId(chatId).
                filter(session -> Objects.equals(session.userId(), userId)).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "会话不存在或不属于当前用户"));
    }

    private String resolveTraceId(String requestedTraceId, String chatId, Long userId) {
        String traceId = requestedTraceId == null ? "" : requestedTraceId.trim();
        if (traceId.isEmpty()) {
            traceId = aiTraceRepository.findLatestByConversationId(chatId, userId).
                    map(AiTrace::traceId).
                    map(value -> value == null ? "" : value.trim()).
                    orElse("");
        }
        return traceId.length() <= MAX_TRACE_ID_LENGTH ? traceId : traceId.substring(0, MAX_TRACE_ID_LENGTH);
    }

    private String currentKnowledgeVersion() {
        try {
            KnowledgeVersionManager.ActiveKnowledge active = knowledgeVersionManager.current();
            return active.versionId() + ":" + active.versionNo();
        } catch (RuntimeException e) {
            log.warn("读取当前知识库版本失败，反馈不记录知识版本", e);
            return "";
        }
    }

    private String collectToolTrace(String traceId) {
        if (traceId.isEmpty()) {
            return "";
        }
        try {
            return operationLogRepository.search(null, null, traceId, TOOL_TRACE_LOG_LIMIT).stream().
                    filter(this::isToolTraceLog).
                    map(OperationLog::message).
                    filter(message -> message != null && !message.isBlank()).
                    map(String::trim).
                    collect(Collectors.joining("\n"));
        } catch (RuntimeException e) {
            log.warn("读取反馈工具轨迹失败 traceId={}", traceId, e);
            return "";
        }
    }

    private boolean isToolTraceLog(OperationLog operationLog) {
        // ToolAudit 记录工具调用与确认/拒绝，AiRound 记录模型/工具轮次轨迹；其余日志用明确文案兜底
        if ("ToolAudit".equals(operationLog.logger()) || "AiRound".equals(operationLog.logger())) {
            return true;
        }
        String message = operationLog.message();
        return message != null
                && (message.contains("AI工具调用") || message.contains("AI工具轮次")
                || message.contains("confirm-approve") || message.contains("confirm-reject")
                || message.contains("等待用户确认"));
    }

    private String normalizeComment(String comment) {
        return comment == null ? "" : comment.trim();
    }

    private int safeLimit(Integer limit) {
        if (limit == null) {
            return DEFAULT_LIMIT;
        }
        return Math.max(1, Math.min(limit, MAX_LIMIT));
    }

    private FeedbackResponse toFeedbackResponse(AiFeedback feedback) {
        return new FeedbackResponse(feedback.id(), feedback.traceId(), feedback.chatId(), feedback.rating(),
                feedback.knowledgeVersion(), feedback.toolTrace(), feedback.comment(), feedback.createTime());
    }

    private FeedbackCandidateResponse toCandidateResponse(AiFeedback feedback) {
        List<ChatMessage> recent = chatMessageRepository.listRecent(feedback.chatId(), RECENT_MESSAGE_LIMIT);
        String latestQuestion = recent.stream().
                filter(message -> "user".equals(message.role())).
                map(ChatMessage::content).
                filter(Objects::nonNull).
                reduce((previous, current) -> current).
                orElse("");
        List<MessageResponse> messages = recent.stream().
                map(message -> new MessageResponse(message.id(), message.role(), message.content(),
                        message.tokenCount(), message.createTime())).
                toList();
        return new FeedbackCandidateResponse(feedback.id(), feedback.traceId(), feedback.chatId(),
                feedback.userId(), feedback.rating(), feedback.knowledgeVersion(), feedback.toolTrace(),
                feedback.comment(), feedback.createTime(), latestQuestion, messages);
    }
}
