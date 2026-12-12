package com.ticket.config.nacos;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Nacos 配置中心客户端配置。
 *
 * <p>只覆盖配置中心需要的字段；注册中心（Eureka）不在这里，本项目仍用 Eureka 做服务发现。
 * 所有字段都可被环境变量占位符覆盖，例如 application.yml 里写
 * {@code server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}}。</p>
 *
 * <p>为什么不用 spring-cloud-starter-alibaba-nacos-config：该 starter 的 2023.0.3.2 版本
 * 编译时依赖 Spring Boot 3.2 的 {@code org.springframework.boot.actuate.*} 与
 * {@code org.springframework.boot.BootstrapRegistry}，这些包在 Boot 4.2 已迁移/删除，
 * 本地离线仓库也没有与 Boot 4.2 对齐的 SCA 版本。因此这里直接用 Nacos 官方客户端
 * 接入 Boot 4.2 的 ConfigData 扩展点，行为与 starter 的 config-data 模式一致。</p>
 */
@ConfigurationProperties(prefix = NacosConfigProperties.PREFIX)
public class NacosConfigProperties {

    /** 配置前缀，与 Spring Cloud Alibaba 的命名保持一致，降低迁移/认知成本。 */
    public static final String PREFIX = "spring.cloud.nacos.config";

    /** 是否启用 Nacos 配置中心；关闭后 nacos: 开头的 import 会被忽略，只用本地配置。 */
    private boolean enabled = true;

    /** Nacos 服务端地址，多个地址用逗号分隔。 */
    private String serverAddr = "127.0.0.1:8848";

    /** 命名空间；留空或 public 表示使用默认命名空间。 */
    private String namespace = "";

    /** 默认分组，import 里可以用 ?group=xxx 覆盖。 */
    private String group = "DEFAULT_GROUP";

    /** dataId 没写扩展名时使用的默认扩展名，支持 yml/yaml/properties。 */
    private String fileExtension = "yml";

    /** Nacos 开启鉴权时使用；默认关闭鉴权，留空即可。 */
    private String username;

    private String password;

    /** 单次拉取配置的超时时间（毫秒）。 */
    private int timeout = 3000;

    /** 是否监听配置变更并热刷新；默认开启。 */
    private boolean refreshEnabled = true;

    /** 配置优先级：REMOTE 表示 Nacos 覆盖本地 application.yml，LOCAL 相反。 */
    private Preference preference = Preference.REMOTE;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getServerAddr() {
        return serverAddr;
    }

    public void setServerAddr(String serverAddr) {
        this.serverAddr = serverAddr;
    }

    public String getNamespace() {
        return namespace;
    }

    public void setNamespace(String namespace) {
        this.namespace = namespace;
    }

    public String getGroup() {
        return group;
    }

    public void setGroup(String group) {
        this.group = group;
    }

    public String getFileExtension() {
        return fileExtension;
    }

    public void setFileExtension(String fileExtension) {
        this.fileExtension = fileExtension;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getPassword() {
        return password;
    }

    public void setPassword(String password) {
        this.password = password;
    }

    public int getTimeout() {
        return timeout;
    }

    public void setTimeout(int timeout) {
        this.timeout = timeout;
    }

    public boolean isRefreshEnabled() {
        return refreshEnabled;
    }

    public void setRefreshEnabled(boolean refreshEnabled) {
        this.refreshEnabled = refreshEnabled;
    }

    public Preference getPreference() {
        return preference;
    }

    public void setPreference(Preference preference) {
        this.preference = preference;
    }

    /** 配置优先级：远程覆盖本地，或本地覆盖远程。 */
    public enum Preference {
        /** Nacos 中的配置优先（适合把可调参数集中到配置中心）。 */
        REMOTE,
        /** 本地 application.yml 优先（适合本地联调时临时覆盖远端配置）。 */
        LOCAL
    }
}
