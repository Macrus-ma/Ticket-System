package com.ticket.common.web.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.security.identity.ServiceIdentity;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Optional;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class ServiceIdentityFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(ServiceIdentityFilter.class);

    private final ServiceIdentity identity;

    public ServiceIdentityFilter(ServiceIdentity identity) {
        this.identity = identity;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !ServiceIdentity.protects(request.getServletPath());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        Optional<String> caller = identity.verifyCaller(request.getHeader(CommonConstants.HEADER_SERVICE_TOKEN));
        if (caller.isPresent()) {
            request.setAttribute(ServiceIdentity.CALLER_ATTRIBUTE, caller.get());
            filterChain.doFilter(request, response);
            return;
        }
        log.warn("拒绝非法内部接口调用 path={} remote={}", request.getRequestURI(), request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":40300,\"message\":\"无权访问该资源\",\"data\":null}");
    }
}
