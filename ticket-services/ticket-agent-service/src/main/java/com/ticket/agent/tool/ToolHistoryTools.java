package com.ticket.agent.tool;

import com.ticket.agent.service.impl.ToolHistoryService;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.StringUtils;

/**
 * 历史工具结果详情只读工具；只返回当前用户、当前会话内的脱敏证据。
 */
public class ToolHistoryTools {

    private final ToolHistoryService toolHistoryService;

    private final Long userId;

    private final String chatId;

    public ToolHistoryTools(ToolHistoryService toolHistoryService, Long userId, String chatId) {
        this.toolHistoryService = toolHistoryService;
        this.userId = userId;
        this.chatId = chatId;
    }

    @Tool(name = "getToolResultDetail",
            description = "按历史工具结果索引中的 handle 查看当前用户、当前会话内的脱敏详情；不会返回未脱敏原文")
    public String getToolResultDetail(
            @ToolParam(description = "历史工具结果索引中的 handle") String handle) {
        if (!StringUtils.hasText(handle)) {
            return "查询工具结果详情失败：缺少 handle。";
        }
        return toolHistoryService.detail(userId, chatId, handle.trim()).
                map(detail -> "工具结果详情（脱敏）：\n"
                        + "handle：" + detail.handle() + "\n"
                        + "tool：" + detail.toolName() + "\n"
                        + "status：" + detail.status() + "\n"
                        + "summary：" + detail.summary() + "\n"
                        + "详情：\n" + detail.maskedPayload()).
                orElse("未找到可查看的工具结果，可能已过期或不属于当前会话。");
    }
}
