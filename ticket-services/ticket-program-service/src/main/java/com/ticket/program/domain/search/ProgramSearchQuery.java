package com.ticket.program.domain.search;

/**
 * 节目搜索条件。
 */
public record ProgramSearchQuery(
        Long cityId,
        Long categoryId,
        String keyword,
        Integer page,
        Integer size,
        String sort,
        boolean onlyOnSaleAndUpcoming
) {
    public long offset() {
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null || size < 1 ? 10 : size;
        return (long) (pageNo - 1) * pageSize;
    }

    public int pageSize() {
        return size == null || size < 1 ? 10 : size;
    }
}
