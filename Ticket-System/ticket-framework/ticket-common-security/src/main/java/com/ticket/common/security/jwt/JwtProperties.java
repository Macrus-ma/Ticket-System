package com.ticket.common.security.jwt;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 配置。密钥只能通过环境变量注入，禁止写进受版本控制的配置文件。
 */
@ConfigurationProperties(prefix = "ticket.jwt")
public class JwtProperties {

    /** 签名密钥，至少 32 字节 */
    private String secret;

    /** 过期时间（分钟） */
    private long expireMinutes = 120;

    private String issuer = "ticket-system";

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public long getExpireMinutes() {
        return expireMinutes;
    }

    public void setExpireMinutes(long expireMinutes) {
        this.expireMinutes = expireMinutes;
    }

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }
}
