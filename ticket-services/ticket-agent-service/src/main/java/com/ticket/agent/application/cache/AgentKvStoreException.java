package com.ticket.agent.application.cache;

/**
 * 键值存储访问失败。上层据此走确定性哈希兜底或 fail-closed，而不是把异常直接抛给模型。
 */
public class AgentKvStoreException extends RuntimeException {

    public AgentKvStoreException(String message, Throwable cause) {
        super(message, cause);
    }
}
