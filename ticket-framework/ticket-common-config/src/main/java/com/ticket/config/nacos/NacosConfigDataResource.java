package com.ticket.config.nacos;

import org.springframework.boot.context.config.ConfigDataResource;

/**
 * 一个 Nacos 配置资源，对应 spring.config.import 里的一条 nacos:dataId。
 *
 * <p>相等性只由 group + dataId 决定：ConfigData 在解析阶段会去重，
 * 同一个 dataId 被多个 profile 重复 import 时只会加载一次。</p>
 */
public class NacosConfigDataResource extends ConfigDataResource {

    private final String dataId;

    private final String group;

    private final String suffix;

    private final boolean refreshEnabled;

    private final boolean optional;

    private final NacosConfigProperties properties;

    public NacosConfigDataResource(String dataId, String group, String suffix, boolean refreshEnabled,
                                   boolean optional, NacosConfigProperties properties) {
        this.dataId = dataId;
        this.group = group;
        this.suffix = suffix;
        this.refreshEnabled = refreshEnabled;
        this.optional = optional;
        this.properties = properties;
    }

    public String getDataId() {
        return dataId;
    }

    public String getGroup() {
        return group;
    }

    /** 配置内容格式：yml / yaml / properties。 */
    public String getSuffix() {
        return suffix;
    }

    public boolean isRefreshEnabled() {
        return refreshEnabled;
    }

    /** import 时是否写了 optional: 前缀；决定 Nacos 不可用时是降级还是启动失败。 */
    public boolean isOptional() {
        return optional;
    }

    public NacosConfigProperties getProperties() {
        return properties;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof NacosConfigDataResource resource)) {
            return false;
        }
        return dataId.equals(resource.dataId) && group.equals(resource.group);
    }

    @Override
    public int hashCode() {
        return 31 * dataId.hashCode() + group.hashCode();
    }

    @Override
    public String toString() {
        return "NacosConfig[dataId=" + dataId + ", group=" + group + ", optional=" + optional + "]";
    }
}
