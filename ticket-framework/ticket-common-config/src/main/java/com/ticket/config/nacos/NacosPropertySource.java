package com.ticket.config.nacos;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.core.env.EnumerablePropertySource;

/**
 * 可热更新的 Nacos 配置属性源。
 *
 * <p>Spring 自带的 MapPropertySource 把配置 Map 存在 final 字段里，无法在配置变更时
 * 整体替换；而 Environment 里持有的又是属性源实例本身，所以这里自己维护一份
 * 可替换的 Map，Nacos 推送新内容时原地替换，Environment 读到的值立即生效。</p>
 *
 * <p>继承 {@link EnumerablePropertySource} 是为了让 Binder / actuator `/actuator/env`
 * 能枚举出配置键（排查“某个值到底从哪来”时很有用），而不只是支持按 key 读取。</p>
 */
public class NacosPropertySource extends EnumerablePropertySource<Map<String, Object>> {

    private final String group;

    private final String dataId;

    private volatile Map<String, Object> values = Collections.emptyMap();

    public NacosPropertySource(String group, String dataId) {
        super("nacos-" + group + "-" + dataId);
        this.group = group;
        this.dataId = dataId;
    }

    public String getGroup() {
        return group;
    }

    public String getDataId() {
        return dataId;
    }

    @Override
    public Object getProperty(String name) {
        return values.get(name);
    }

    @Override
    public boolean containsProperty(String name) {
        return values.containsKey(name);
    }

    @Override
    public String[] getPropertyNames() {
        return values.keySet().toArray(new String[0]);
    }

    /** 当前配置快照，只读。 */
    public Map<String, Object> values() {
        return values;
    }

    /**
     * 用最新拉取到的配置替换当前值。
     *
     * @return 替换前的值，用于计算本次真正变化了哪些 key
     */
    Map<String, Object> update(Map<String, Object> newValues) {
        Map<String, Object> previous = this.values;
        this.values = (newValues == null || newValues.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(newValues));
        return previous;
    }
}
