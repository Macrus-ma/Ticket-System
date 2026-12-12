package com.ticket.config.nacos;

import com.alibaba.nacos.api.config.ConfigService;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

/**
 * Nacos 配置热更新自动配置。
 *
 * <p>只有配置加载（ConfigData 阶段）无法把 ApplicationContext 传进来，
 * 所以热更新相关能力在主容器里通过这个自动配置装配：注册刷新执行器，
 * 并在容器关闭时集中释放 Nacos 客户端。</p>
 */
@AutoConfiguration
@ConditionalOnClass(ConfigService.class)
@ConditionalOnProperty(prefix = NacosConfigProperties.PREFIX, name = "enabled", havingValue = "true", matchIfMissing = true)
public class NacosConfigRefreshAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public NacosConfigRefresher nacosConfigRefresher() {
        return new NacosConfigRefresher();
    }

    @Bean
    @ConditionalOnMissingBean
    public NacosConfigClientShutdown nacosConfigClientShutdown() {
        return new NacosConfigClientShutdown();
    }

    /** 容器关闭时释放 Nacos 客户端连接。 */
    public static class NacosConfigClientShutdown implements DisposableBean {

        @Override
        public void destroy() {
            NacosConfigClientManager.shutdownAll();
        }
    }
}
