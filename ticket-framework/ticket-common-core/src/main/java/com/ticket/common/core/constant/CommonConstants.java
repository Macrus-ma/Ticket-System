package com.ticket.common.core.constant;

/**
 * 全局常量：请求头、角色、Redis 前缀。
 * 网关与业务服务通过签名凭证传递登录态，业务服务之间通过内部令牌校验来源。
 */
public final class CommonConstants {

    private CommonConstants() {
    }

    /** 链路追踪 ID */
    public static final String HEADER_TRACE_ID = "X-Trace-Id";
    /** 网关到业务服务的请求签名 */
    public static final String HEADER_GATEWAY_TOKEN = "X-Ticket-Gateway-Token";

    /** 在网关清理的外部用户标识头 */
    public static final String HEADER_USER_ID = "X-User-Id";
    /** 在网关清理的外部用户角色头 */
    public static final String HEADER_USER_ROLE = "X-User-Role";
    /** 内部服务调用令牌（Feign 拦截器写入） */
    public static final String HEADER_SERVICE_TOKEN = "X-Service-Token";
    /** 幂等键，前端下单时传入 */
    public static final String HEADER_IDEMPOTENCY_KEY = "X-Idempotency-Key";

    public static final String ROLE_USER = "USER";
    public static final String ROLE_ADMIN = "ADMIN";

    /** Redis key 统一前缀，避免多项目共用 Redis 时冲突 */
    public static final String REDIS_KEY_PREFIX = "ticket:";

    public static final String MDC_TRACE_ID = "traceId";
    public static final String MDC_USER_ID = "userId";

    /** 分页参数上限，防止恶意大分页拖垮数据库 */
    public static final int MAX_PAGE_SIZE = 100;
}
