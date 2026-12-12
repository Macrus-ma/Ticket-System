package com.ticket.program.application.command;

/**
 * 节目分组保存命令（新增/编辑共用）。编辑时 status 未传则保留原状态。
 */
public record ProgramGroupSaveCommand(
        String name,
        Integer sort,
        Integer status
) {
}
