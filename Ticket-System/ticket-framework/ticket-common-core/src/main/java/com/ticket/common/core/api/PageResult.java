package com.ticket.common.core.api;

import java.io.Serializable;
import java.util.List;

/**
 * 分页响应结构。
 */
public record PageResult<T>(List<T> records, long total, int page, int size) implements Serializable {

    public static <T> PageResult<T> of(List<T> records, long total, int page, int size) {
        return new PageResult<>(records, total, page, size);
    }

    public static <T> PageResult<T> empty(int page, int size) {
        return new PageResult<>(List.of(), 0L, page, size);
    }
}
