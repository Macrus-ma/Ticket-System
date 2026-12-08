package com.ticket.common.core.context;

/**
 * 当前登录用户。由网关解析 JWT 后通过 Header 传到业务服务，再由 TraceIdFilter 写入 ThreadLocal。
 *
 * @param userId  用户 ID
 * @param role    角色：USER / ADMIN
 * @param traceId 链路追踪 ID
 */
public record CurrentUser(Long userId, String role, String traceId) {

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }
}
