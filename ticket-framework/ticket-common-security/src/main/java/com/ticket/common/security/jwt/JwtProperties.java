package com.ticket.common.security.jwt;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * JWT 配置。密钥只能通过环境变量注入，禁止写进受版本控制的配置文件。
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.jwt")
public class JwtProperties {

    /** 签名密钥，至少 32 字节 */
    private String secret;

    /** 过期时间（分钟） */
    private long expireMinutes = 120;

    private String issuer = "ticket-system";
}
