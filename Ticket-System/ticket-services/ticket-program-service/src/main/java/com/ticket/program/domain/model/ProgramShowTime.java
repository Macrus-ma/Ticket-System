package com.ticket.program.domain.model;

import java.time.LocalDateTime;

/**
 * 演出场次领域模型（一个节目可有多场）。
 * 与节目主表的 show_time 并存：主表那一场用于列表展示与下单快照，
 * 场次表承载“一个节目多场演出”的展示与后续扩展，避免动到已有下单链路。
 */
public record ProgramShowTime(
        Long id,
        Long programId,
        LocalDateTime showTime,
        Integer status
) {
}
