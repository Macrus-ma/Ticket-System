package com.ticket.config.nacos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.alibaba.nacos.api.config.ConfigService;
import org.apache.commons.logging.Log;

import org.springframework.boot.bootstrap.BootstrapRegistry.InstanceSupplier;
import org.springframework.boot.context.config.ConfigDataLocation;
import org.springframework.boot.context.config.ConfigDataLocationResolver;
import org.springframework.boot.context.config.ConfigDataLocationResolverContext;
import org.springframework.boot.context.config.Profiles;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;

/**
 * 解析 application.yml 里的 {@code spring.config.import: nacos:xxx.yml?group=yyy}。
 *
 * <p>DataId 形态：{@code nacos:<dataId>[?group=<group>][&refreshEnabled=<true|false>]}
 * <ul>
 *   <li>dataId 必填，建议带扩展名（yml/yaml/properties），扩展名决定解析方式；</li>
 *   <li>group 缺省取 {@code spring.cloud.nacos.config.group}；</li>
 *   <li>refreshEnabled 缺省取 {@code spring.cloud.nacos.config.refresh-enabled}。</li>
 * </ul></p>
 */
public class NacosConfigDataLocationResolver
        implements ConfigDataLocationResolver<NacosConfigDataResource>, Ordered {

    /** import 前缀，最终写成 nacos:dataId.yml 或 optional:nacos:dataId.yml。 */
    public static final String PREFIX = "nacos:";

    private static final String PARAM_GROUP = "group";

    private static final String PARAM_REFRESH_ENABLED = "refreshEnabled";

    private static final List<String> SUPPORTED_SUFFIXES = List.of("yml", "yaml", "properties");

    private final Log log;

    public NacosConfigDataLocationResolver(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(getClass());
    }

    @Override
    public int getOrder() {
        // 排在 StandardConfigDataLocationResolver 之前，避免 nacos: 被当成普通文件路径
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public boolean isResolvable(ConfigDataLocationResolverContext context, ConfigDataLocation location) {
        if (!location.hasPrefix(PREFIX)) {
            return false;
        }
        return context.getBinder().bind(NacosConfigProperties.PREFIX + ".enabled", Boolean.class).orElse(true);
    }

    @Override
    public List<NacosConfigDataResource> resolve(ConfigDataLocationResolverContext context,
                                                 ConfigDataLocation location) {
        return Collections.emptyList();
    }

    @Override
    public List<NacosConfigDataResource> resolveProfileSpecific(ConfigDataLocationResolverContext context,
                                                                ConfigDataLocation location, Profiles profiles) {
        NacosConfigProperties properties = loadProperties(context.getBinder());
        if (!properties.isEnabled()) {
            log.info("[Nacos Config] spring.cloud.nacos.config.enabled=false，忽略 " + location);
            return Collections.emptyList();
        }

        NacosLocation parsed = parse(location, properties);
        ConfigService client;
        try {
            client = NacosConfigClientManager.getOrCreate(properties);
        }
        catch (RuntimeException ex) {
            if (location.isOptional()) {
                log.warn("[Nacos Config] 初始化 Nacos 客户端失败，已跳过 " + location + "：" + ex.getMessage(), ex);
                return Collections.emptyList();
            }
            throw ex;
        }
        // 交给 ConfigDataLoader 复用同一个客户端实例
        context.getBootstrapContext().registerIfAbsent(ConfigService.class, InstanceSupplier.of(client));
        return new ArrayList<>(List.of(new NacosConfigDataResource(parsed.dataId(), parsed.group(), parsed.suffix(),
                parsed.refreshEnabled(), location.isOptional(), properties)));
    }

    private NacosConfigProperties loadProperties(Binder binder) {
        return binder.bind(NacosConfigProperties.PREFIX, Bindable.of(NacosConfigProperties.class))
                .orElseGet(NacosConfigProperties::new);
    }

    private NacosLocation parse(ConfigDataLocation location, NacosConfigProperties properties) {
        String raw = location.getNonPrefixedValue(PREFIX);
        String[] parts = raw.split("\\?", 2);
        String dataId = parts[0].trim();
        if (dataId.isEmpty()) {
            throw new IllegalArgumentException(
                    "spring.config.import 缺少 Nacos dataId，正确写法示例：optional:nacos:ticket-user-service.yml?group=ticket-system");
        }

        String group = properties.getGroup();
        boolean refreshEnabled = properties.isRefreshEnabled();
        if (parts.length == 2) {
            for (String pair : parts[1].split("&")) {
                String[] keyValue = pair.split("=", 2);
                if (keyValue.length != 2) {
                    continue;
                }
                String key = keyValue[0].trim();
                String value = keyValue[1].trim();
                if (PARAM_GROUP.equals(key)) {
                    group = value;
                }
                else if (PARAM_REFRESH_ENABLED.equals(key)) {
                    refreshEnabled = Boolean.parseBoolean(value);
                }
            }
        }

        String suffix = fileExtension(dataId, properties.getFileExtension());
        if (!SUPPORTED_SUFFIXES.contains(suffix)) {
            throw new IllegalArgumentException("不支持的 Nacos 配置格式：" + suffix
                    + "（dataId=" + dataId + "），仅支持 " + SUPPORTED_SUFFIXES);
        }
        return new NacosLocation(dataId, group, suffix, refreshEnabled);
    }

    private String fileExtension(String dataId, String defaultExtension) {
        int dot = dataId.lastIndexOf('.');
        if (dot > 0 && dot < dataId.length() - 1) {
            return dataId.substring(dot + 1).toLowerCase();
        }
        return defaultExtension.toLowerCase();
    }

    /** 解析后的 import 参数。 */
    private record NacosLocation(String dataId, String group, String suffix, boolean refreshEnabled) {
    }
}
