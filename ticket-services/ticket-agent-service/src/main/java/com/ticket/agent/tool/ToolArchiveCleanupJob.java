package com.ticket.agent.tool;

import com.ticket.agent.service.impl.ToolHistoryService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 定期清理超过 MySQL 保留期的工具归档记录。 */
@Component
@RequiredArgsConstructor
public class ToolArchiveCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(ToolArchiveCleanupJob.class);

    private final ToolHistoryService toolHistoryService;

    @Scheduled(cron = "${ticket.ai.tool-history.cleanup-cron:0 45 3 * * ?}")
    public void cleanupExpiredArchive() {
        int deleted = toolHistoryService.cleanupExpired();
        if (deleted > 0) {
            log.info("清理过期工具归档记录 {} 条", deleted);
        }
    }
}
