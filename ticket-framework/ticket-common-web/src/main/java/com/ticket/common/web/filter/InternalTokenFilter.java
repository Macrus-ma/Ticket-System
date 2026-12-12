package com.ticket.common.web.filter;

import com.ticket.common.core.constant.CommonConstants;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 内部接口守卫：/internal/** 只允许携带正确 X-Internal-Token 的服务间调用。
 * 网关只路由 /api/**，正常外部请求不会命中该过滤器；这里再兜底一层，防止误开放端口被直接调用。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 5)
public class InternalTokenFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(InternalTokenFilter.class);

    private final String internalToken;

    public InternalTokenFilter(@Value("${ticket.internal-token:}") String internalToken) {
        this.internalToken = internalToken;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        // 本地调试允许未配置内部令牌；生产环境必须配置
        if (internalToken == null || internalToken.isBlank()) {
            filterChain.doFilter(request, response);
            return;
        }
        String provided = request.getHeader(CommonConstants.HEADER_INTERNAL_TOKEN);
        if (internalToken.equals(provided)) {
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
