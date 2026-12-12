package com.ticket.order.infrastructure.config;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.exception.ForbiddenException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * /internal/** 只允许服务间调用，校验 Feign 拦截器透传的 X-Internal-Token。
 * 未配置令牌时放行（本地开发/单机演示），容器部署通过 INTERNAL_TOKEN 环境变量开启强校验。
 */
@Component
public class InternalTokenInterceptor implements HandlerInterceptor {

    private final String expectedToken;

    public InternalTokenInterceptor(@Value("${ticket.internal-token:}") String expectedToken) {
        this.expectedToken = expectedToken;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (expectedToken == null || expectedToken.isBlank()) {
            return true;
        }
        String actualToken = request.getHeader(CommonConstants.HEADER_INTERNAL_TOKEN);
        if (!expectedToken.equals(actualToken)) {
            throw new ForbiddenException("内部接口令牌校验失败");
        }
        return true;
    }
}
