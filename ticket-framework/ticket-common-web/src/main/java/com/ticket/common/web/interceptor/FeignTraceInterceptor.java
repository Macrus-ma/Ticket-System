package com.ticket.common.web.interceptor;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.util.TraceUtils;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.stereotype.Component;

/**
 * Feign 调用时透传 traceId，关联跨服务日志。
 */
@Component
@ConditionalOnClass(RequestInterceptor.class)
public class FeignTraceInterceptor implements RequestInterceptor {

    @Override
    public void apply(RequestTemplate template) {
        String traceId = TraceUtils.getTraceId();
        if (traceId != null) {
            template.header(CommonConstants.HEADER_TRACE_ID, traceId);
        }
    }
}
