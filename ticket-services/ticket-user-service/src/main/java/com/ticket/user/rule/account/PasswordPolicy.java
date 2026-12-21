package com.ticket.user.rule.account;

import java.util.regex.Pattern;

/**
 * 密码强度规则：8-32 位且同时包含字母与数字。
 * 由业务规则类统一校验，保证注册/改密等所有入口使用同一规则。
 */
public final class PasswordPolicy {

    private static final Pattern PATTERN = Pattern.compile("^(?=.*[A-Za-z])(?=.*\\d).{8,32}$");

    private PasswordPolicy() {
    }

    public static boolean isValid(String rawPassword) {
        return rawPassword != null && PATTERN.matcher(rawPassword).matches();
    }

    public static String invalidMessage() {
        return "密码需为 8-32 位，且同时包含字母和数字";
    }
}
