package com.ticket.agent.infrastructure.persistence.mapper;

import lombok.Getter;
import lombok.Setter;

/**
 * 当日统计查询行。字段名与 SQL 别名一致，交给 MyBatis 自动映射。
 */
@Getter
@Setter
public class TodayStatsRow {

    private Long totalCount;

    private Long successCount;

    private Long avgLatencyMs;

    private Long totalTokens;
}
