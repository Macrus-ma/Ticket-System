package com.ticket.gateway.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 渠道签名配置（开放 API 防篡改 / 防重放）。
 * <p>
 * 为什么放在配置里：签名开关、需要签名的路径、时间戳窗口、nonce TTL 都随运营策略变化，
 * 写死在代码里每次调整都要发版。配置契约见 gateway application.yml 的
 * {@code ticket.gateway.signature} 段，字段名通过 Spring Boot 松散绑定映射（如 required-paths → requiredPaths）。
 * </p>
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "ticket.gateway.signature")
public class ChannelSignatureProperties {

    /** 总开关；关闭后所有请求不再验签（只建议在本地联调时关闭） */
    private boolean enabled = true;

    /** 必须带签名的 Ant 风格路径；默认只覆盖开放 API，浏览器端 JWT 接口不参与 */
    private List<String> requiredPaths = new ArrayList<>(List.of("/api/open/**"));

    /** 渠道配置缓存 key（Redis Hash：field=渠道 code，value=渠道 JSON） */
    private String channelCacheKey = "ticket:basedata:channel";

    /** 时间戳容忍窗口（秒）：偏差超过该值视为旧请求重放 */
    private long timestampToleranceSeconds = 300;

    /** 防重放 nonce 的 Redis key 前缀 */
    private String nonceKeyPrefix = "ticket:gateway:nonce:";

    /** nonce 在 Redis 中的保留时长（秒），通常与时间戳窗口一致 */
    private long nonceTtlSeconds = 300;

    /** 签名相关请求头名，做成配置以便兼容不同渠道的既有约定 */
    private Headers headers = new Headers();

    @Getter
    @Setter
    public static class Headers {

        /** 渠道编码 */
        private String channel = "X-Channel-Code";

        /** 请求时间戳（毫秒） */
        private String timestamp = "X-Timestamp";

        /** 随机串，防止同一请求被重复提交 */
        private String nonce = "X-Nonce";

        /** 签名值：Base64(SHA256withRSA(signContent)) */
        private String sign = "X-Sign";
    }
}
