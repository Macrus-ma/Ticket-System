package com.ticket.agent.infrastructure.mcp;

import io.modelcontextprotocol.client.McpSyncClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MCP 工具目录。
 * <p>
 * 把 ticket-agent-service 内置 MCP 工具服务的运维工具接到运维助手：懒加载 + 失败冷却 + 降级。
 * <ul>
 *     <li><b>懒加载</b>：应用启动时不强连 MCP Server（配置 initialized=false），首个运维请求才建立连接，
 *         避免 MCP Server 没启动时拖垮 agent 启动；</li>
 *     <li><b>失败冷却</b>：连接/列工具失败后冷却一段时间，期间直接返回空工具集，
 *         防止每个请求都等满 3 秒超时；</li>
 *     <li><b>降级</b>：MCP 不可用时运维助手仍可使用本地 OpsTools（直连 actuator），功能不中断。</li>
 * </ul>
 */
@Component
public class McpToolCatalog {

    private static final Logger log = LoggerFactory.getLogger(McpToolCatalog.class);

    private static final ToolCallback[] EMPTY = new ToolCallback[0];

    private final ObjectProvider<List<McpSyncClient>> syncClients;

    private final ObjectProvider<SyncMcpToolCallbackProvider> callbackProvider;

    private final long retryCooldownMillis;

    private volatile ToolCallback[] cached = EMPTY;

    private volatile long nextRetryAt;

    private volatile String lastError;

    public McpToolCatalog(ObjectProvider<List<McpSyncClient>> syncClients,
                          ObjectProvider<SyncMcpToolCallbackProvider> callbackProvider,
                          @Value("${ticket.ai.mcp.retry-cooldown-ms:30000}") long retryCooldownMillis) {
        this.syncClients = syncClients;
        this.callbackProvider = callbackProvider;
        this.retryCooldownMillis = Math.max(1_000L, retryCooldownMillis);
    }

    /**
     * 当前可用的 MCP 工具；不可用时返回空数组（调用方降级为本地工具）。
     */
    public ToolCallback[] toolCallbacks() {
        if (cached.length > 0) {
            return cached;
        }
        long now = System.currentTimeMillis();
        if (now < nextRetryAt) {
            return EMPTY;
        }
        synchronized (this) {
            if (cached.length > 0) {
                return cached;
            }
            if (System.currentTimeMillis() < nextRetryAt) {
                return EMPTY;
            }
            try {
                List<McpSyncClient> clients = syncClients.getIfAvailable();
                int clientCount = clients == null ? 0 : clients.size();
                if (clients != null) {
                    for (McpSyncClient client : clients) {
                        if (!client.isInitialized()) {
                            client.initialize();
                        }
                    }
                }
                // ObjectProvider 未装配/工具列表为空都视为「无 MCP 工具」，用 Optional 一条链表达
                SyncMcpToolCallbackProvider provider = callbackProvider.getIfAvailable();
                cached = Optional.ofNullable(provider).
                        map(SyncMcpToolCallbackProvider::getToolCallbacks).
                        filter(callbacks -> callbacks.length > 0).
                        orElse(EMPTY);
                nextRetryAt = 0L;
                lastError = null;
                log.info("MCP 工具加载完成 count={} clients={}", cached.length, clientCount);
                return cached;
            } catch (RuntimeException e) {
                lastError = e.getMessage();
                nextRetryAt = System.currentTimeMillis() + retryCooldownMillis;
                log.warn("MCP 工具加载失败，{}ms 内运维助手降级为本地工具：{}", retryCooldownMillis, e.getMessage());
                return EMPTY;
            }
        }
    }

    /** 运维接口展示 MCP 连接状态 */
    public Map<String, Object> status() {
        List<McpSyncClient> clients = syncClients.getIfAvailable();
        int clientCount = clients == null ? 0 : clients.size();
        long initialized = clients == null ? 0
                : clients.stream().filter(McpSyncClient::isInitialized).count();
        return Map.of(
                "clients", clientCount,
                "initializedClients", initialized,
                "toolCount", cached.length,
                "lastError", lastError == null ? "" : lastError,
                "retryCooldownMs", retryCooldownMillis);
    }
}
