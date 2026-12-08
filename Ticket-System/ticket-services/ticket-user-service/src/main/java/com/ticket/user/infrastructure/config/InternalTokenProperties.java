package com.ticket.user.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 内部接口令牌。绑定 ticket.internal-token（环境变量 INTERNAL_TOKEN）。
 */
@ConfigurationProperties(prefix = "ticket")
public class InternalTokenProperties {

    private String internalToken;

    public String getInternalToken() {
        return internalToken;
    }

    public void setInternalToken(String internalToken) {
        this.internalToken = internalToken;
    }
}
