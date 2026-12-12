package com.ticket.config.nacos;

import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;

import com.alibaba.nacos.api.NacosFactory;
import com.alibaba.nacos.api.PropertyKeyConst;
import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Nacos 配置客户端管理：同一个服务实例内，按 serverAddr + namespace + 账号复用同一个
 * ConfigService。
 *
 * <p>Nacos 客户端内部维护 gRPC 长连接与本地缓存，重复创建客户端会成倍增加连接数，
 * 因此必须复用；服务进程关闭时统一 shutdown。</p>
 */
final class NacosConfigClientManager {

    private static final Logger log = LoggerFactory.getLogger(NacosConfigClientManager.class);

    private static final Map<String, ConfigService> CLIENTS = new ConcurrentHashMap<>();

    private NacosConfigClientManager() {
    }

    static ConfigService getOrCreate(NacosConfigProperties properties) {
        String key = cacheKey(properties);
        return CLIENTS.computeIfAbsent(key, ignored -> create(properties));
    }

    private static ConfigService create(NacosConfigProperties properties) {
        Properties nacosProperties = new Properties();
        nacosProperties.put(PropertyKeyConst.SERVER_ADDR, properties.getServerAddr());
        if (hasText(properties.getUsername())) {
            nacosProperties.put(PropertyKeyConst.USERNAME, properties.getUsername());
        }
        if (hasText(properties.getPassword())) {
            nacosProperties.put(PropertyKeyConst.PASSWORD, properties.getPassword());
        }
        // namespace 留空或 public 都表示默认命名空间，Nacos 客户端要求默认命名空间传空串
        String namespace = properties.getNamespace();
        if (hasText(namespace) && !"public".equalsIgnoreCase(namespace)) {
            nacosProperties.put(PropertyKeyConst.NAMESPACE, namespace);
        }
        try {
            log.info("[Nacos Config] 创建配置客户端 serverAddr={}, namespace={}", properties.getServerAddr(),
                    hasText(namespace) ? namespace : "public");
            return NacosFactory.createConfigService(nacosProperties);
        }
        catch (NacosException ex) {
            throw new IllegalStateException(
                    "创建 Nacos 配置客户端失败（serverAddr=" + properties.getServerAddr() + "）：" + ex.getErrMsg(), ex);
        }
    }

    static void shutdownAll() {
        CLIENTS.forEach((key, client) -> {
            try {
                client.shutDown();
                log.info("[Nacos Config] 配置客户端已关闭: {}", key);
            }
            catch (NacosException ex) {
                // 关闭失败只影响连接回收，不影响已加载的配置，记录后继续关闭其余客户端
                log.warn("[Nacos Config] 关闭配置客户端失败: {}", key, ex);
            }
        });
        CLIENTS.clear();
    }

    private static String cacheKey(NacosConfigProperties properties) {
        return properties.getServerAddr() + "|" + nullToEmpty(properties.getNamespace()) + "|"
                + nullToEmpty(properties.getUsername());
    }

    private static String nullToEmpty(String value) {
        return (value != null) ? value : "";
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
