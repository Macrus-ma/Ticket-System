package com.ticket.common.web.interceptor;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.util.TraceUtils;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Component;

/**
 * Feign 调用时透传 traceId 与内部令牌，保证跨服务链路可追踪、内部接口可校验。
 * 内部令牌统一从配置项 ticket.internal-token 读取（对应环境变量 INTERNAL_TOKEN）。
 */
@Component
@ConditionalOnClass(RequestInterceptor.class)
public class FeignTraceInterceptor implements RequestInterceptor {

    private final String internalToken;

    public FeignTraceInterceptor(@Value("${ticket.internal-token:}") String internalToken) {
        this.internalToken = internalToken;
    }

    @Override
    public void apply(RequestTemplate template) {
        String traceId = TraceUtils.getTraceId();
        if (traceId != null) {
            template.header(CommonConstants.HEADER_TRACE_ID, traceId);
        }
        if (internalToken != null && !internalToken.isBlank()) {
            template.header(CommonConstants.HEADER_INTERNAL_TOKEN, internalToken);
        }
    }
}
