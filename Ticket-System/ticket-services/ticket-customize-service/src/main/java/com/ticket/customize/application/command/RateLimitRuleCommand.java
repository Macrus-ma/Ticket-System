package com.ticket.customize.application.command;

import java.util.List;

/**
 * 限流规则新增/编辑命令。interfaces 层的请求 DTO 转成命令后再进应用层，
 * 这样应用层不依赖 Web 校验注解，后续接 RPC / 定时任务复用同一套业务校验。
 */
public record RateLimitRuleCommand(
        String name,
        List<String> paths,
        String dimension,
        Integer limit,
        Long windowSeconds,
        Integer priority,
        Boolean enabled
) {
}
