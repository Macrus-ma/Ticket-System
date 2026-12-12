package com.ticket.config.nacos;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.alibaba.nacos.api.config.ConfigService;
import com.alibaba.nacos.api.exception.NacosException;
import org.apache.commons.logging.Log;

import org.springframework.boot.context.config.ConfigData;
import org.springframework.boot.context.config.ConfigDataLoader;
import org.springframework.boot.context.config.ConfigDataLoaderContext;
import org.springframework.boot.context.config.ConfigDataResourceNotFoundException;
import org.springframework.boot.env.PropertiesPropertySourceLoader;
import org.springframework.boot.env.PropertySourceLoader;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.boot.origin.OriginTrackedValue;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ByteArrayResource;

/**
 * 从 Nacos 拉取配置并转成 Spring Environment 的属性源。
 *
 * <p>两条降级路径：
 * <ul>
 *   <li>import 写了 optional: 且 Nacos 不可用 → 记警告后返回 null，服务继续用本地配置启动；</li>
 *   <li>dataId 在 Nacos 中不存在 → 视为空配置，不报错（便于新服务先上线再补配置）。</li>
 * </ul></p>
 */
public class NacosConfigDataLoader implements ConfigDataLoader<NacosConfigDataResource> {

    private final Log log;

    public NacosConfigDataLoader(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(getClass());
    }

    @Override
    public ConfigData load(ConfigDataLoaderContext context, NacosConfigDataResource resource) {
        ConfigService client = resolveClient(context, resource);

        String content;
        try {
            content = client.getConfig(resource.getDataId(), resource.getGroup(),
                    resource.getProperties().getTimeout());
        }
        catch (NacosException ex) {
            if (resource.isOptional()) {
                log.warn("[Nacos Config] 拉取配置失败，降级使用本地配置 " + resource + "：" + ex.getErrMsg(), ex);
                return null;
            }
            throw new ConfigDataResourceNotFoundException(resource, ex);
        }

        Map<String, Object> values = parse(resource, content);
        NacosPropertySource propertySource = NacosPropertySourceRegistry.getOrCreate(resource.getGroup(),
                resource.getDataId());
        propertySource.update(values);

        // 配置中心不可用时（如 Nacos 未启动），getConfig 会返回 null 而不是抛异常：
        // 此时不注册监听——客户端会不停重试长轮询，日志被 ERROR 刷屏，而且拉不到配置也无法热更新。
        String serverStatus = client.getServerStatus();
        boolean nacosAvailable = "UP".equalsIgnoreCase(serverStatus);
        if (resource.isRefreshEnabled() && nacosAvailable) {
            NacosConfigListenerRegistry.register(client, resource, propertySource, log);
        }

        if (values.isEmpty()) {
            if (nacosAvailable) {
                log.info("[Nacos Config] 配置不存在或为空，跳过 " + resource);
            }
            else {
                log.warn("[Nacos Config] 配置中心不可用（状态=" + serverStatus + "），使用本地配置启动且暂不热更新：" + resource);
            }
        }
        else {
            log.info("[Nacos Config] 加载配置成功 " + resource + "，共 " + values.size() + " 项，热更新="
                    + (resource.isRefreshEnabled() && nacosAvailable));
        }

        List<ConfigData.Option> options = new ArrayList<>();
        options.add(ConfigData.Option.IGNORE_IMPORTS);
        options.add(ConfigData.Option.IGNORE_PROFILES);
        if (resource.getProperties().getPreference() == NacosConfigProperties.Preference.REMOTE) {
            // 标记为 profile-specific：让 Nacos 配置排在本地 application.yml 之后，实现“远端覆盖本地”
            options.add(ConfigData.Option.PROFILE_SPECIFIC);
        }
        return new ConfigData(List.of(propertySource), options.toArray(new ConfigData.Option[0]));
    }

    private ConfigService resolveClient(ConfigDataLoaderContext context, NacosConfigDataResource resource) {
        if (context.getBootstrapContext().isRegistered(ConfigService.class)) {
            ConfigService registered = context.getBootstrapContext().get(ConfigService.class);
            if (registered != null) {
                return registered;
            }
        }
        return NacosConfigClientManager.getOrCreate(resource.getProperties());
    }

    /**
     * 把 Nacos 里的配置文本解析成扁平 Map（同一层级的 key 冲突时后面的覆盖前面的）。
     *
     * <p>解析复用 Spring Boot 自己的 YAML/Properties 加载器，保证与本地 application.yml
     * 的类型转换、YAML 语法、多文档行为一致。</p>
     */
    static Map<String, Object> parse(NacosConfigDataResource resource, String content) {
        if (content == null || content.isBlank()) {
            return Collections.emptyMap();
        }
        PropertySourceLoader loader = "properties".equalsIgnoreCase(resource.getSuffix())
                ? new PropertiesPropertySourceLoader()
                : new YamlPropertySourceLoader();
        List<PropertySource<?>> sources;
        try {
            sources = loader.load(resource.getDataId(),
                    new ByteArrayResource(content.getBytes(StandardCharsets.UTF_8)));
        }
        catch (IOException ex) {
            throw new IllegalStateException("解析 Nacos 配置失败：" + resource, ex);
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        for (PropertySource<?> source : sources) {
            if (source instanceof MapPropertySource mapSource) {
                for (Map.Entry<String, Object> entry : mapSource.getSource().entrySet()) {
                    merged.put(entry.getKey(), unwrap(entry.getValue()));
                }
            }
        }
        return merged;
    }

    private static Object unwrap(Object value) {
        // Boot 的 YAML 加载器会把值包成 OriginTrackedValue（记录来源行号），这里还原成普通值
        return (value instanceof OriginTrackedValue tracked) ? tracked.getValue() : value;
    }
}
