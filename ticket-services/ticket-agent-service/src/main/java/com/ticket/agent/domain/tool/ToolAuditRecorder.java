package com.ticket.agent.domain.tool;

import com.ticket.agent.domain.model.OperationLog;
import com.ticket.agent.domain.repository.OperationLogRepository;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.core.util.TraceUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 工具调用审计。
 * <p>
 * 为什么落在 d_operation_log：这是平台已有的“运维操作/错误日志”表，运维助手本来就能按 traceId 检索，
 * 复用它的好处是模型侧（queryAiTraces / queryOperationLogs）与人工排查看到同一份记录，
 * 不需要为新表引入建表脚本与权限改造。
 * </p>
 * <p>
 * 成功/失败判定：工具方法按约定不向模型抛异常，而是返回中文可读文本（见 TicketTools 类注释），
 * 因此异常只在框架层出现；真正的业务失败会以「失败」字样出现在返回文本里。
 * 这里同时看异常与返回文本：异常 → ERROR；返回含「失败」→ WARN；其余 → INFO。
 * </p>
 * <p>
 * OpsTools 没有 userId/chatId（运维助手不绑定某个购票用户），用 traceId 标识调用方、缺失时退化为 "system"。
 * </p>
 */
@Component
public class ToolAuditRecorder {

    private static final Logger log = LoggerFactory.getLogger(ToolAuditRecorder.class);

    private static final String SERVICE_NAME = "ticket-agent-service";

    private static final String LOGGER_NAME = "ToolAudit";

    private static final String SYSTEM_ACTOR = "system";

    private static final String FAILURE_MARK = "失败";

    private static final int MAX_ERROR_LENGTH = 200;

    private final OperationLogRepository operationLogRepository;

    public ToolAuditRecorder(OperationLogRepository operationLogRepository) {
        this.operationLogRepository = operationLogRepository;
    }

    /**
     * 记录一次工具调用。审计本身失败不能影响工具主流程，所以整段吞异常只打日志。
     *
     * @param toolName 工具名（@Tool 注解里的 name）
     * @param userId   发起用户；OpsTools 场景为 null
     * @param chatId   会话 id；OpsTools 场景为 null
     * @param costMs   调用耗时
     * @param result   工具返回文本；异常时为 null
     * @param error    工具抛出的异常；正常返回时为 null
     */
    public void record(String toolName, Long userId, String chatId, long costMs, String result, Throwable error) {
        try {
            String traceId = TraceUtils.currentTraceIdOrEmpty();
            String actor = userId != null
                    ? String.valueOf(userId)
                    : (traceId.isBlank() ? SYSTEM_ACTOR : "trace:" + traceId);
            boolean failed = error != null || (result != null && result.contains(FAILURE_MARK));
            String level = error != null ? "ERROR" : (failed ? "WARN" : "INFO");
            StringBuilder message = new StringBuilder().
                    append("AI工具调用 tool=").append(toolName).
                    append(" actor=").append(actor).
                    append(" chatId=").append(chatId == null || chatId.isBlank() ? "-" : chatId).
                    append(" 耗时=").append(Math.max(0L, costMs)).append("ms").
                    append(" 结果=").append(failed ? "失败" : "成功");
            if (error != null) {
                message.append(" 异常=").append(shorten(error.getMessage()));
            }
            OperationLog operationLog = new OperationLog(
                    SnowflakeIdGenerator.getInstance().nextId(),
                    SERVICE_NAME,
                    level,
                    LOGGER_NAME,
                    traceId,
                    userId,
                    message.toString(),
                    null);
            operationLogRepository.save(operationLog);
        } catch (RuntimeException e) {
            // 审计是旁路观测：落库失败绝不能反向影响工具主流程，所以这里吞掉只记日志
            log.warn("写入工具调用审计失败 tool={}", toolName, e);
        }
    }

    private String shorten(String text) {
        if (text == null || text.isBlank()) {
            return "-";
        }
        String singleLine = text.replaceAll("\\s+", " ").trim();
        return singleLine.length() <= MAX_ERROR_LENGTH
                ? singleLine : singleLine.substring(0, MAX_ERROR_LENGTH) + "...";
    }
}
