package com.ticket.user.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 实名数据加密配置。密钥只允许来自环境变量 DATA_KEY，禁止写进受版本控制的配置文件。
 */
@ConfigurationProperties(prefix = "ticket.security")
public class DataSecurityProperties {

    /** Base64 编码的 32 字节 AES-GCM 密钥 */
    private String dataKey;

    public String getDataKey() {
        return dataKey;
    }

    public void setDataKey(String dataKey) {
        this.dataKey = dataKey;
    }
}
