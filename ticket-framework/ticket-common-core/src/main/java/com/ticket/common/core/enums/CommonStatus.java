package com.ticket.common.core.enums;

/**
 * 通用启用/禁用状态，对应数据库 status 字段（1 启用，0 禁用）。
 */
public enum CommonStatus {

    DISABLED(0, "禁用"),
    ENABLED(1, "启用");

    private final int code;
    private final String description;

    CommonStatus(int code, String description) {
        this.code = code;
        this.description = description;
    }

    public int getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }
}
