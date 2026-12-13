package com.ticket.common.security.jwt;

import com.ticket.common.core.context.CurrentUser;

import java.util.List;

/** Redis 中登录会话的公共键与 Cookie 名称。 */
public final class LoginSessions {

    public static final String COOKIE = "ticket_session";

    private LoginSessions() {
    }

    public static String generationKey(Long userId) {
        return prefix(userId) + ":generation";
    }

    public static String sessionKey(Long userId, String sessionId) {
        return prefix(userId) + ":session:" + sessionId;
    }

    public static List<String> keys(CurrentUser user) {
        return List.of(generationKey(user.userId()), sessionKey(user.userId(), user.sessionId()));
    }

    private static String prefix(Long userId) {
        return "ticket:user:auth:{" + userId + "}";
    }
}
