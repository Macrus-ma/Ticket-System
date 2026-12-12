package com.ticket.config.nacos;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.cloud.context.environment.EnvironmentChangeEvent;
import org.springframework.cloud.context.scope.refresh.RefreshScope;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationContextAware;

/**
 * Nacos 配置热更新执行器。
 *
 * <p>配置变更时按顺序做三件事：
 * <ol>
 *   <li>属性源里的值已被 {@link NacosPropertySource#update(Map)} 换成新值，Environment 立即读到新配置；</li>
 *   <li>发布 {@link EnvironmentChangeEvent}，触发 {@code @ConfigurationProperties} bean 重新绑定；</li>
 *   <li>刷新 {@code @RefreshScope} bean，让 {@code @Value} 注入的字段也跟着变。</li>
 * </ol>
 * 不直接调用 Spring Cloud 的 ContextRefresher，是因为它会重新执行整套 ConfigData 加载，
 * 对配置中心场景属于不必要的重活，而且刷新链路不透明。</p>
 */
public class NacosConfigRefresher implements ApplicationContextAware {

    private static final Logger log = LoggerFactory.getLogger(NacosConfigRefresher.class);

    /**
     * ConfigData 阶段（属性源加载）没有 ApplicationContext 可用，监听回调又只能走静态入口，
     * 所以这里用静态句柄指向主容器装配的刷新器；@ConditionalOnMissingBean 保证单实例，
     * 启动早期（容器未就绪）收到推送时按「仅更新属性源」降级处理。
     */
    private static volatile NacosConfigRefresher instance;

    private volatile ApplicationContext applicationContext;

    public NacosConfigRefresher() {
        instance = this;
    }

    @Override
    public void setApplicationContext(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    /**
     * Nacos 监听线程回调入口。
     *
     * <p>启动早期（ApplicationContext 尚未就绪）收到推送时只更新属性源，不发布刷新事件：
     * 此刻容器还没创建完 bean，不存在需要刷新的对象。</p>
     */
    static void onConfigChanged(String group, String dataId, Map<String, Object> oldValues,
                                Map<String, Object> newValues) {
        NacosConfigRefresher refresher = instance;
        ApplicationContext context = (refresher != null) ? refresher.applicationContext : null;
        if (context == null) {
            log.debug("[Nacos Config] 容器未就绪，仅更新属性源 dataId={}, group={}", dataId, group);
            return;
        }
        refresher.refresh(context, group, dataId, oldValues, newValues);
    }

    private void refresh(ApplicationContext context, String group, String dataId, Map<String, Object> oldValues,
                         Map<String, Object> newValues) {
        Set<String> changedKeys = changedKeys(oldValues, newValues);
        if (changedKeys.isEmpty()) {
            log.debug("[Nacos Config] 配置内容无变化，跳过刷新 dataId={}, group={}", dataId, group);
            return;
        }
        context.publishEvent(new EnvironmentChangeEvent(context, changedKeys));

        RefreshScope refreshScope = context.getBeanProvider(RefreshScope.class).getIfAvailable();
        if (refreshScope != null) {
            try {
                refreshScope.refreshAll();
            }
            catch (RuntimeException ex) {
                // 刷新 @RefreshScope bean 失败不应影响已经生效的 Environment 值
                log.warn("[Nacos Config] 刷新 @RefreshScope bean 失败 dataId={}", dataId, ex);
            }
        }
        log.info("[Nacos Config] 配置已热更新 dataId={}, group={}, 变更键={}", dataId, group, changedKeys);
    }

    private static Set<String> changedKeys(Map<String, Object> oldValues, Map<String, Object> newValues) {
        Set<String> changed = new LinkedHashSet<>();
        for (Map.Entry<String, Object> entry : newValues.entrySet()) {
            if (!oldValues.containsKey(entry.getKey()) || !Objects.equals(oldValues.get(entry.getKey()), entry.getValue())) {
                changed.add(entry.getKey());
            }
        }
        for (String key : oldValues.keySet()) {
            if (!newValues.containsKey(key)) {
                changed.add(key);
            }
        }
        return changed;
    }
}
