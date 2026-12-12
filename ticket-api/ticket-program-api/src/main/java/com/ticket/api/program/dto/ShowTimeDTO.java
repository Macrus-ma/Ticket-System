package com.ticket.api.program.dto;

import java.time.LocalDateTime;

/**
 * 演出场次。一个节目可有多场，接口按开演时间升序返回。
 * status：1 启用、0 停用（见 d_program_show_time.status 注释）。
 */
public record ShowTimeDTO(
        Long id,
        Long programId,
        LocalDateTime showTime,
        Integer status
) {
}
