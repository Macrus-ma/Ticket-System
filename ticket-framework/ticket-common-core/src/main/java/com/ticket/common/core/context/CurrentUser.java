package com.ticket.common.core.context;

/**
 * 当前登录用户，由业务服务从网关签名凭证恢复。
 *
 * @param userId  用户 ID
 * @param role    角色：USER / ADMIN / CHECKER
 * @param traceId 链路追踪 ID
 * @param sessionId 登录会话 ID
 */
public record CurrentUser(Long userId, String role, String traceId, String sessionId) {

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    public boolean isChecker() {
        return "CHECKER".equals(role);
    }

    public boolean hasRole(String expected) {
        return expected != null && expected.equals(role);
    }
}
