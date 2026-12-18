package com.ticket.common.core.enums;

/**
 * 用户角色：普通用户、核销员（现场验票）、管理员。
 */
public enum UserRole {

    USER("普通用户"),
    ADMIN("管理员"),
    CHECKER("核销员");

    private final String description;

    UserRole(String description) {
        this.description = description;
    }

    public String getDescription() {
        return description;
    }
}
