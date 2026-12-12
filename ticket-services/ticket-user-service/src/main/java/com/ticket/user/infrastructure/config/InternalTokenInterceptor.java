package com.ticket.user.infrastructure.config;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.exception.ForbiddenException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 内部接口令牌校验。
 * <p>
 * 生产环境由网关屏蔽 /internal/**，但容器网络内仍可能被直接访问，因此服务端再校验一次
 * X-Internal-Token。未配置令牌时放行，保证本地开发（不注入 INTERNAL_TOKEN）不阻塞联调；
 * 生产部署必须配置该变量。
 */
public class InternalTokenInterceptor implements HandlerInterceptor {

    private final InternalTokenProperties properties;

    public InternalTokenInterceptor(InternalTokenProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String expected = properties.getInternalToken();
        if (expected == null || expected.isBlank()) {
            return true;
        }
        String actual = request.getHeader(CommonConstants.HEADER_INTERNAL_TOKEN);
        if (actual == null || !constantTimeEquals(expected, actual)) {
            throw new ForbiddenException("内部接口调用令牌无效，请通过 X-Internal-Token 传入服务间令牌");
        }
        return true;
    }

    /** 固定时间比较，避免通过响应耗时猜测令牌 */
    private boolean constantTimeEquals(String expected, String actual) {
        return java.security.MessageDigest.isEqual(
                expected.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                actual.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
