package com.ticket.common.core.util;

import com.ticket.common.core.constant.CommonConstants;
import org.slf4j.MDC;

/**
 * 链路追踪工具。traceId 只在入口（网关）生成，其余服务只透传。
 */
public final class TraceUtils {

    private TraceUtils() {
    }

    public static String getTraceId() {
        return MDC.get(CommonConstants.MDC_TRACE_ID);
    }

    public static String currentTraceIdOrEmpty() {
        String traceId = getTraceId();
        return traceId == null ? "" : traceId;
    }
}
