package com.ticket.common.web.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 请求入口过滤器：
 * <ol>
 *     <li>生成或透传 traceId，写入 MDC 与响应头；</li>
 *     <li>从网关写入的 Header 还原当前登录用户，写入 {@link UserContext}；</li>
 *     <li>请求结束后清理 ThreadLocal 与 MDC，避免线程池复用导致串号。</li>
 * </ol>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceIdFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = request.getHeader(CommonConstants.HEADER_TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            traceId = SnowflakeIdGenerator.getInstance().nextIdString();
        }
        MDC.put(CommonConstants.MDC_TRACE_ID, traceId);
        response.setHeader(CommonConstants.HEADER_TRACE_ID, traceId);

        String userIdHeader = request.getHeader(CommonConstants.HEADER_USER_ID);
        String role = request.getHeader(CommonConstants.HEADER_USER_ROLE);
        if (userIdHeader != null && !userIdHeader.isBlank()) {
            try {
                UserContext.set(new CurrentUser(Long.valueOf(userIdHeader), role == null ? CommonConstants.ROLE_USER : role, traceId));
            } catch (NumberFormatException ignored) {
                // 非法用户头按匿名处理，真正的拦截交给网关
            }
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            UserContext.clear();
            MDC.remove(CommonConstants.MDC_TRACE_ID);
        }
    }
}
