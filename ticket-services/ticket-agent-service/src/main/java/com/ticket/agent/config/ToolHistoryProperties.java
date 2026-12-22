package com.ticket.agent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 跨轮工具结果历史配置。默认开启；Redis 保存短期详情与索引，MySQL 保存长期归档。
 * 加密归档密钥单独由环境变量 AGENT_TOOL_ARCHIVE_KEY 提供，不进入普通配置对象。
 */
@Data
@ConfigurationProperties(prefix = "ticket.ai.tool-history")
public class ToolHistoryProperties {

    private boolean enabled = true;

    private long redisTtlHours = 24L;

    private int mysqlRetentionDays = 30;

    private int maxIndexEntries = 10;

    private int maxDetailChars = 4000;

    private String cleanupCron = "0 45 3 * * ?";
}
