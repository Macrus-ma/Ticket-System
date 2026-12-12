package com.ticket.common.core.enums;

/**
 * 用户角色。当前只有普通用户与管理员两类，后续可扩展运营角色。
 */
public enum UserRole {

    USER("普通用户"),
    ADMIN("管理员");

    private final String description;

    UserRole(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
