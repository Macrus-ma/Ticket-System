package com.ticket.common.web.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.util.TraceUtils;
import com.ticket.common.security.identity.ServiceIdentity;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/** 还原网关用户上下文，并在响应中返回 Micrometer Tracing 的链路 ID。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 6)
public class TicketRequestContextFilter extends OncePerRequestFilter {

    private final ServiceIdentity identity;

    private final boolean mcp;

    public TicketRequestContextFilter(ServiceIdentity identity, @Value("${spring.application.name:}") String service) {
        this.identity = identity;
        // MCP 服务端已并入 ticket-agent-service：/mcp 仍按 MCP 协议对外开放，不走网关令牌
        this.mcp = service.equals("ticket-agent-service");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = TraceUtils.getTraceId();
        if (traceId != null) {
            response.setHeader(CommonConstants.HEADER_TRACE_ID, traceId);
        }

        String path = request.getRequestURI();
        String servletPath = request.getServletPath();
        if (!ServiceIdentity.protects(servletPath) && !isActuator(servletPath)
                && !(mcp && servletPath.equals("/mcp"))) {
            var gateway = identity.verifyGateway(request.getHeader(CommonConstants.HEADER_GATEWAY_TOKEN),
                    request.getMethod(), path, traceId);
            if (gateway.isEmpty()) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":40300,\"message\":\"无权访问该资源\",\"data\":null}");
                return;
            }
            if (gateway.get().user() != null) {
                UserContext.set(gateway.get().user());
            }
        }
        try {
            filterChain.doFilter(request, response);
        } finally {
            UserContext.clear();
        }
    }
    private boolean isActuator(String path) {
        return path.equals("/actuator") || path.startsWith("/actuator/");
    }
}
