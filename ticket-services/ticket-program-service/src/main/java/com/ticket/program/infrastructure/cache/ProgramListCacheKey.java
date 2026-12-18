package com.ticket.program.infrastructure.cache;

/**
 * 节目列表短缓存键，分页/筛选/排序组合必须全部参与，避免不同请求串结果。
 */
public record ProgramListCacheKey(Long cityId, Long categoryId, String keyword,
                                  int page, int size, String sort) {
}
