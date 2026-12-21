package com.ticket.user.repository.account;

import java.time.Duration;

/**
 * 登录会话与失败计数仓储。
 * <p>
 * 会话用于网关鉴权和登出撤销；失败计数用于 5 次锁定 15 分钟，防止密码暴力破解。
 * 失败计数按“登录账号”维度统计：手机号和邮箱各自独立，避免一个账号被另一个账号的失败次数牵连。
 * </p>
 */
public interface LoginSessionRepository {

    void saveSession(Long userId, String sessionId, Duration ttl);

    void deleteSession(Long userId, String sessionId);

    void revokeAll(Long userId);

    /** 失败次数 +1，返回本次累计次数；首次写入时设置 15 分钟过期。account 为手机号或邮箱 */
    int incrementFailure(String account);

    int getFailureCount(String account);

    void clearFailure(String account);
}
