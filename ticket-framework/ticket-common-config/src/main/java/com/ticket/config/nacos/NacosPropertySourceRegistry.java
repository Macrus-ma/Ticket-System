package com.ticket.config.nacos;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 已加载 Nacos 配置属性源的注册表。
 *
 * <p>ConfigData 在刷新环境时可能重复加载同一个 dataId，这里保证同一个
 * group + dataId 始终复用同一个属性源实例，否则热更新修改的是旧实例，
 * Environment 里生效的仍是新实例，刷新就失效了。</p>
 */
final class NacosPropertySourceRegistry {

    private static final Map<String, NacosPropertySource> SOURCES = new ConcurrentHashMap<>();

    private NacosPropertySourceRegistry() {
    }

    static NacosPropertySource getOrCreate(String group, String dataId) {
        return SOURCES.computeIfAbsent(key(group, dataId), ignored -> new NacosPropertySource(group, dataId));
    }

    static NacosPropertySource get(String group, String dataId) {
        return SOURCES.get(key(group, dataId));
    }

    static Collection<NacosPropertySource> all() {
        return Collections.unmodifiableCollection(SOURCES.values());
    }

    private static String key(String group, String dataId) {
        return group + "@" + dataId;
    }
}
