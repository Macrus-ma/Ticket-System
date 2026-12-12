package com.ticket.program.application.command;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 演出场次保存命令（新增/编辑共用）。编辑时 status 未传则保留原状态。
 */
public record ProgramShowTimeSaveCommand(
        LocalDateTime showTime,
        Integer status,
        List<TicketCategoryCommand> categories
) {
}
