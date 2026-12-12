package com.ticket.common.web.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.TraceUtils;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 还原网关用户上下文，并在响应中返回 Micrometer Tracing 的链路 ID。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 6)
public class TicketRequestContextFilter extends OncePerRequestFilter {

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = TraceUtils.getTraceId();
        if (traceId != null) {
            response.setHeader(CommonConstants.HEADER_TRACE_ID, traceId);
        }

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
        }
    }
}
