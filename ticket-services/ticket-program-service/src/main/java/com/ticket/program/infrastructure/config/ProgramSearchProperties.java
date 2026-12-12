package com.ticket.program.infrastructure.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 节目搜索（Elasticsearch）配置。
 */
@ConfigurationProperties(prefix = "ticket.program.es")
public class ProgramSearchProperties {

    /** 是否启用 ES 搜索；关闭时列表/搜索全部走 MySQL，便于无 ES 环境运行 */
    private boolean enabled = true;

    private String indexName = "ticket_program";

    /** 启动时是否重建索引（默认 true，保证已有 DB 数据能被搜索到） */
    private boolean reindexOnStartup = true;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getIndexName() {
        return indexName;
    }

    public void setIndexName(String indexName) {
        this.indexName = indexName;
    }

    public boolean isReindexOnStartup() {
        return reindexOnStartup;
    }

    public void setReindexOnStartup(boolean reindexOnStartup) {
        this.reindexOnStartup = reindexOnStartup;
    }
}
