package com.ticket.user.domain.repository;

import java.time.Duration;

/**
 * 登录会话与失败计数仓储。
 * <p>
 * 会话用于登出后立即失效（网关可选校验）；失败计数用于 5 次锁定 15 分钟，防止密码暴力破解。
 */
public interface LoginSessionRepository {

    void saveSession(Long userId, String token, Duration ttl);

    void deleteSession(Long userId);

    /** 失败次数 +1，返回本次累计次数；首次写入时设置 15 分钟过期 */
    int incrementFailure(String mobile);

    int getFailureCount(String mobile);

    void clearFailure(String mobile);
}
