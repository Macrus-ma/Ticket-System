package com.ticket.agent.application;

import com.ticket.agent.domain.model.AiFeedback;
import com.ticket.agent.domain.model.AiTrace;
import com.ticket.agent.domain.model.AiTraceTodayStats;
import com.ticket.agent.domain.model.ChatMessage;
import com.ticket.agent.domain.model.ChatSession;
import com.ticket.agent.domain.model.ConversationStat;
import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.AiFeedbackRepository;
import com.ticket.agent.domain.repository.AiTraceRepository;
import com.ticket.agent.domain.repository.ChatMessageRepository;
import com.ticket.agent.domain.repository.ChatSessionRepository;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.agent.infrastructure.config.AgentAiProperties;
import com.ticket.agent.infrastructure.rag.KnowledgeVersionManager;
import com.ticket.agent.interfaces.dto.FeedbackCandidateResponse;
import com.ticket.agent.interfaces.dto.FeedbackRequest;
import com.ticket.agent.interfaces.dto.FeedbackResponse;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * 反馈闭环用例单测：用内存仓储替代 MyBatis，覆盖归属校验、评分校验、上下文补齐与候选导出。
 */
class FeedbackServiceTest {

    private static final Long OWNER_ID = 7L;

    private static final String OWNER_CHAT_ID = "chat-1";

    private final InMemoryFeedbackRepository feedbackRepository = new InMemoryFeedbackRepository();

    private final InMemoryChatSessionRepository sessionRepository = new InMemoryChatSessionRepository();

    private final InMemoryChatMessageRepository messageRepository = new InMemoryChatMessageRepository();

    private final InMemoryAiTraceRepository traceRepository = new InMemoryAiTraceRepository();

    private final InMemoryOperationLogRepository operationLogRepository = new InMemoryOperationLogRepository();

    private FeedbackService service;

    @BeforeEach
    void setUp() {
        LocalDateTime now = LocalDateTime.now();
        sessionRepository.save(new ChatSession(1L, OWNER_CHAT_ID, OWNER_ID, "agent", "退票咨询", now, now));
        messageRepository.save(new ChatMessage(1L, OWNER_CHAT_ID, "user", "退票手续费怎么算？", 5, now.minusSeconds(5)));
        messageRepository.save(new ChatMessage(2L, OWNER_CHAT_ID, "assistant", "按购票规则……", 10, now));
        traceRepository.save(trace(1L, "trace-old", OWNER_CHAT_ID, OWNER_ID, now.minusMinutes(2)));
        traceRepository.save(trace(2L, "trace-latest", OWNER_CHAT_ID, OWNER_ID, now));
        operationLogRepository.save(new OperationLog(1L, "ticket-agent-service", "INFO", "ToolAudit",
                "trace-latest", OWNER_ID,
                "AI工具调用 tool=createOrder actor=7 chatId=chat-1 耗时=12ms 结果=成功", now));
        operationLogRepository.save(new OperationLog(2L, "ticket-agent-service", "INFO", "AiRound",
                "trace-latest", OWNER_ID,
                "AI模型轮次 round=1 model=deepseek-chat chatId=chat-1 工具=queryMyOrders 结束=stop", now));
        operationLogRepository.save(new OperationLog(3L, "ticket-agent-service", "INFO", "OtherLogger",
                "trace-latest", OWNER_ID, "普通业务日志不应进入工具轨迹", now));
        service = new FeedbackService(feedbackRepository, sessionRepository, messageRepository, traceRepository,
                operationLogRepository, knowledgeVersionManager(12L, 3));
    }

    @Test
    @DisplayName("提交反馈校验会话归属，并补齐最近链路、知识版本与工具轨迹")
    void submitsFeedbackWithResolvedContext() {
        FeedbackResponse response = service.submit(OWNER_ID,
                new FeedbackRequest(OWNER_CHAT_ID, null, 1, " 回答清楚 "));

        assertThat(response.id()).isNotNull();
        assertThat(response.traceId()).isEqualTo("trace-latest");
        assertThat(response.chatId()).isEqualTo(OWNER_CHAT_ID);
        assertThat(response.rating()).isEqualTo(1);
        assertThat(response.knowledgeVersion()).isEqualTo("12:3");
        assertThat(response.comment()).isEqualTo("回答清楚");
        assertThat(response.toolTrace())
                .contains("AI工具调用 tool=createOrder")
                .contains("AI模型轮次 round=1")
                .doesNotContain("普通业务日志不应进入工具轨迹");
        assertThat(feedbackRepository.saved).hasSize(1);
        assertThat(feedbackRepository.saved.getFirst().userId()).isEqualTo(OWNER_ID);
    }

    @Test
    @DisplayName("反馈他人会话被拒绝且不落库")
    void rejectsFeedbackForAnotherUsersSession() {
        Throwable thrown = catchThrowable(() ->
                service.submit(8L, new FeedbackRequest(OWNER_CHAT_ID, null, 1, "越权反馈")));

        BusinessException error = businessError(thrown);
        assertThat(error.getCode()).isEqualTo(ResultCode.NOT_FOUND.getCode());
        assertThat(error.getMessage()).isEqualTo("会话不存在或不属于当前用户");
        assertThat(feedbackRepository.saved).isEmpty();
    }

    @Test
    @DisplayName("评分只允许有用(1)或没用(-1)，备注不能超过 500 字")
    void rejectsInvalidRatingAndComment() {
        for (Integer rating : new Integer[]{null, 0, 2, -2}) {
            Throwable thrown = catchThrowable(() ->
                    service.submit(OWNER_ID, new FeedbackRequest(OWNER_CHAT_ID, null, rating, null)));
            assertThat(businessError(thrown).getCode()).isEqualTo(ResultCode.PARAM_INVALID.getCode());
            assertThat(thrown.getMessage()).isEqualTo("评分只能为 1（有用）或 -1（没用）");
        }
        String tooLongComment = "字".repeat(501);
        Throwable commentThrown = catchThrowable(() ->
                service.submit(OWNER_ID, new FeedbackRequest(OWNER_CHAT_ID, null, -1, tooLongComment)));
        assertThat(businessError(commentThrown).getCode()).isEqualTo(ResultCode.PARAM_INVALID.getCode());
        assertThat(commentThrown.getMessage()).isEqualTo("反馈备注不能超过 500 字");
        assertThat(feedbackRepository.saved).isEmpty();
    }

    @Test
    @DisplayName("显式传入 traceId 时使用指定链路；没有链路记录时 traceId 留空仍可提交")
    void usesExplicitTraceIdAndAllowsMissingTrace() {
        FeedbackResponse explicit = service.submit(OWNER_ID,
                new FeedbackRequest(OWNER_CHAT_ID, " trace-custom ", -1, ""));
        assertThat(explicit.traceId()).isEqualTo("trace-custom");
        assertThat(explicit.toolTrace()).isEmpty();

        LocalDateTime now = LocalDateTime.now();
        sessionRepository.save(new ChatSession(2L, "chat-no-trace", OWNER_ID, "rule", "规则咨询", now, now));
        FeedbackResponse noTrace = service.submit(OWNER_ID,
                new FeedbackRequest("chat-no-trace", null, 1, null));
        assertThat(noTrace.traceId()).isEmpty();
        assertThat(noTrace.toolTrace()).isEmpty();
        assertThat(feedbackRepository.saved).hasSize(2);
    }

    @Test
    @DisplayName("工具轨迹读取失败不影响反馈提交，降级为空轨迹")
    void degradesWhenToolTraceLookupFails() {
        operationLogRepository.failSearch = true;

        FeedbackResponse response = service.submit(OWNER_ID,
                new FeedbackRequest(OWNER_CHAT_ID, null, 1, "轨迹查询挂了也要能反馈"));

        assertThat(response.traceId()).isEqualTo("trace-latest");
        assertThat(response.toolTrace()).isEmpty();
        assertThat(feedbackRepository.saved).hasSize(1);
    }

    @Test
    @DisplayName("知识库版本读取失败时反馈仍可提交，知识版本降级为空")
    void degradesWhenKnowledgeVersionLookupFails() {
        FeedbackService degraded = new FeedbackService(feedbackRepository, sessionRepository, messageRepository,
                traceRepository, operationLogRepository, new KnowledgeVersionManager(null, null,
                new AgentAiProperties()) {
            @Override
            public ActiveKnowledge current() {
                throw new IllegalStateException("模拟版本查询失败");
            }
        });

        FeedbackResponse response = degraded.submit(OWNER_ID,
                new FeedbackRequest(OWNER_CHAT_ID, null, 1, null));

        assertThat(response.knowledgeVersion()).isEmpty();
        assertThat(response.traceId()).isEqualTo("trace-latest");
    }

    @Test
    @DisplayName("候选样本默认只导出当前用户反馈，管理员可导出全量，并包含最近消息与上下文")
    void listsCandidatesScopedToUserOrAllForAdmin() {
        LocalDateTime now = LocalDateTime.now();
        sessionRepository.save(new ChatSession(2L, "chat-2", 9L, "rule", "检票规则", now, now));
        messageRepository.save(new ChatMessage(3L, "chat-2", "user", "儿童需要什么证件？", 6, now.minusSeconds(3)));
        messageRepository.save(new ChatMessage(4L, "chat-2", "assistant", "请携带有效身份证件。", 8, now));
        service.submit(OWNER_ID, new FeedbackRequest(OWNER_CHAT_ID, null, 1, "我的反馈"));
        service.submit(9L, new FeedbackRequest("chat-2", null, -1, "别家用户的反馈"));

        List<FeedbackCandidateResponse> mine = service.listCandidates(OWNER_ID, false, null);
        assertThat(mine).hasSize(1);
        FeedbackCandidateResponse candidate = mine.getFirst();
        assertThat(candidate.userId()).isEqualTo(OWNER_ID);
        assertThat(candidate.comment()).isEqualTo("我的反馈");
        assertThat(candidate.knowledgeVersion()).isEqualTo("12:3");
        assertThat(candidate.latestQuestion()).isEqualTo("退票手续费怎么算？");
        assertThat(candidate.recentMessages()).extracting("content")
                .containsExactly("退票手续费怎么算？", "按购票规则……");
        assertThat(candidate.toolTrace()).contains("AI工具调用 tool=createOrder");

        List<FeedbackCandidateResponse> all = service.listCandidates(OWNER_ID, true, null);
        assertThat(all).hasSize(2);
        assertThat(all).extracting(FeedbackCandidateResponse::userId).containsExactlyInAnyOrder(OWNER_ID, 9L);
        assertThat(service.listCandidates(OWNER_ID, true, 1)).hasSize(1);

        List<FeedbackResponse> ownList = service.list(OWNER_ID, null);
        assertThat(ownList).hasSize(1);
        assertThat(ownList.getFirst().comment()).isEqualTo("我的反馈");
        assertThat(service.list(9L, null)).hasSize(1);
    }

    private static BusinessException businessError(Throwable thrown) {
        assertThat(thrown).isInstanceOf(BusinessException.class);
        return (BusinessException) thrown;
    }

    private static AiTrace trace(Long id, String traceId, String chatId, Long userId, LocalDateTime createTime) {
        return new AiTrace(id, traceId, chatId, userId, "deepseek-chat", "agent", 1, 1, 2, 100,
                BigDecimal.ZERO, 1, "", createTime);
    }

    private static KnowledgeVersionManager knowledgeVersionManager(long versionId, int versionNo) {
        return new KnowledgeVersionManager(null, null, new AgentAiProperties()) {
            @Override
            public ActiveKnowledge current() {
                return new ActiveKnowledge(versionId, versionNo, "local", "hash", 2, null, List.of(), false);
            }
        };
    }

    private static final class InMemoryFeedbackRepository implements AiFeedbackRepository {

        private static final Comparator<AiFeedback> NEWEST_FIRST =
                Comparator.comparing(AiFeedback::createTime, Comparator.reverseOrder())
                        .thenComparing(AiFeedback::id, Comparator.reverseOrder());

        private final List<AiFeedback> saved = new ArrayList<>();

        @Override
        public void save(AiFeedback feedback) {
            saved.add(feedback);
        }

        @Override
        public List<AiFeedback> listByUser(Long userId, int limit) {
            return saved.stream().
                    filter(feedback -> Objects.equals(feedback.userId(), userId)).
                    sorted(NEWEST_FIRST).
                    limit(limit).
                    toList();
        }

        @Override
        public List<AiFeedback> listLatest(int limit) {
            return saved.stream().sorted(NEWEST_FIRST).limit(limit).toList();
        }
    }

    private static final class InMemoryChatSessionRepository implements ChatSessionRepository {

        private final Map<String, ChatSession> sessions = new ConcurrentHashMap<>();

        @Override
        public void save(ChatSession session) {
            sessions.put(session.chatId(), session);
        }

        @Override
        public Optional<ChatSession> findByChatId(String chatId) {
            return Optional.ofNullable(sessions.get(chatId));
        }

        @Override
        public List<ChatSession> listByUser(Long userId, int limit) {
            return sessions.values().stream().
                    filter(session -> Objects.equals(session.userId(), userId)).
                    limit(limit).
                    toList();
        }

        @Override
        public void deleteByChatId(String chatId) {
            sessions.remove(chatId);
        }

        @Override
        public List<ConversationStat> listConversationStats(int limit) {
            return List.of();
        }
    }

    private static final class InMemoryChatMessageRepository implements ChatMessageRepository {

        private final List<ChatMessage> messages = new ArrayList<>();

        @Override
        public void save(ChatMessage message) {
            messages.add(message);
        }

        @Override
        public List<ChatMessage> listByChatId(String chatId) {
            return messages.stream().filter(message -> message.chatId().equals(chatId)).toList();
        }

        @Override
        public List<ChatMessage> listRecent(String chatId, int limit) {
            List<ChatMessage> ordered = messages.stream().
                    filter(message -> message.chatId().equals(chatId)).
                    sorted(Comparator.comparing(ChatMessage::createTime).
                            thenComparing(ChatMessage::id)).
                    toList();
            if (ordered.size() <= limit) {
                return ordered;
            }
            return ordered.subList(ordered.size() - limit, ordered.size());
        }
    }

    private static final class InMemoryAiTraceRepository implements AiTraceRepository {

        private static final Comparator<AiTrace> NEWEST_FIRST =
                Comparator.comparing(AiTrace::createTime, Comparator.reverseOrder())
                        .thenComparing(AiTrace::id, Comparator.reverseOrder());

        private final List<AiTrace> traces = new ArrayList<>();

        @Override
        public void save(AiTrace trace) {
            traces.add(trace);
        }

        @Override
        public List<AiTrace> listLatest(int limit) {
            return traces.stream().sorted(NEWEST_FIRST).limit(limit).toList();
        }

        @Override
        public AiTraceTodayStats todayStats(LocalDateTime begin) {
            return new AiTraceTodayStats(0L, 0L, 0D, 0L);
        }

        @Override
        public Optional<AiTrace> findLatestByConversationId(String chatId, Long userId) {
            return traces.stream().
                    filter(trace -> Objects.equals(trace.conversationId(), chatId)).
                    filter(trace -> Objects.equals(trace.userId(), userId)).
                    sorted(NEWEST_FIRST).
                    findFirst();
        }
    }

    private static final class InMemoryOperationLogRepository implements OperationLogRepository {

        private final List<OperationLog> logs = new ArrayList<>();

        private boolean failSearch;

        @Override
        public List<OperationLog> search(String keyword, String level, String traceId, int limit) {
            if (failSearch) {
                throw new IllegalStateException("模拟日志查询失败");
            }
            String normalizedTraceId = traceId == null ? "" : traceId.trim();
            return logs.stream().
                    filter(log -> normalizedTraceId.isEmpty()
                            || normalizedTraceId.equals(log.traceId())).
                    limit(limit).
                    toList();
        }

        @Override
        public void save(OperationLog operationLog) {
            logs.add(operationLog);
        }
    }
}
