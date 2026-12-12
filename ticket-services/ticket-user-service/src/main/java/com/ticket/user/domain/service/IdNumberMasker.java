package com.ticket.user.domain.service;

/**
 * 证件号脱敏规则：保留前 3 后 4，中间用 * 填充。
 * 对外接口只允许返回脱敏值，明文只走内部接口。
 */
public final class IdNumberMasker {

    private IdNumberMasker() {
    }

    public static String mask(String idNumber) {
        if (idNumber == null || idNumber.isEmpty()) {
            return "";
        }
        int length = idNumber.length();
        if (length >= 8) {
            return idNumber.substring(0, 3) + "*".repeat(length - 7) + idNumber.substring(length - 4);
        }
        if (length >= 4) {
            return idNumber.charAt(0) + "*".repeat(length - 2) + idNumber.charAt(length - 1);
        }
        // 极短证件号无法保留首尾，整体隐藏，避免脱敏被绕过
        return "*".repeat(length);
    }
}
