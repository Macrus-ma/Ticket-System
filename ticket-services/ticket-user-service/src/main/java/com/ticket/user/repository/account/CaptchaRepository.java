package com.ticket.user.repository.account;

import java.time.Duration;

/**
 * 图形验证码仓储。验证码一次性使用：校验后立即删除，避免同一验证码被重复尝试。
 */
public interface CaptchaRepository {

    void save(String captchaId, String code, Duration ttl);

    /** 校验并删除；返回 true 表示验证码存在且匹配 */
    boolean verifyAndRemove(String captchaId, String code);
}
