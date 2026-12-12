package com.ticket.config.nacos;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.config.listener.Listener;
import com.alibaba.nacos.api.exception.NacosException;
import org.apache.commons.logging.Log;

/**
 * Nacos 配置变更监听注册表。
 *
 * <p>按 group + dataId 去重：Spring 刷新环境时可能重新执行一次 ConfigData 加载，
 * 重复注册监听会导致同一份配置被推送多次、刷新事件翻倍。</p>
 *
 * <p>日志用调用方（ConfigDataLoader）的 DeferredLog 输出：注册发生在 Environment 准备阶段，
 * 此时日志系统尚未初始化，直接拿 slf4j Logger 打日志会丢。</p>
 */
final class NacosConfigListenerRegistry {

    private static final Set<String> REGISTERED = ConcurrentHashMap.newKeySet();

    private NacosConfigListenerRegistry() {
    }

    static void register(ConfigService client, NacosConfigDataResource resource, NacosPropertySource propertySource,
                         Log log) {
        String key = resource.getGroup() + "@" + resource.getDataId();
        if (!REGISTERED.add(key)) {
            return;
        }
        try {
            client.addListener(resource.getDataId(), resource.getGroup(), new Listener() {
                @Override
                public Executor getExecutor() {
                    // null 表示交给 Nacos 客户端自己的通知线程处理，避免额外线程池
                    return null;
                }

                @Override
                public void receiveConfigInfo(String configInfo) {
                    try {
                        Map<String, Object> newValues = NacosConfigDataLoader.parse(resource, configInfo);
                        Map<String, Object> oldValues = propertySource.update(newValues);
                        NacosConfigRefresher.onConfigChanged(resource.getGroup(), resource.getDataId(), oldValues,
                                newValues);
                    }
                    catch (RuntimeException ex) {
                        log.error("[Nacos Config] 处理配置变更失败 " + resource + "，本次忽略", ex);
                    }
                }
            });
            log.info("[Nacos Config] 已监听配置变更 " + key);
        }
        catch (NacosException ex) {
            REGISTERED.remove(key);
            log.warn("[Nacos Config] 注册配置变更监听失败 " + key + "，服务仍可正常启动", ex);
        }
    }
}
