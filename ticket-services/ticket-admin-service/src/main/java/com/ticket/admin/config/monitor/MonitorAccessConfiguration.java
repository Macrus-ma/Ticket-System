package com.ticket.admin.config.monitor;

import com.ticket.common.core.context.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class MonitorAccessConfiguration implements WebMvcConfigurer {

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
                    throws java.io.IOException {
                if (UserContext.isAdmin()) {
                    response.setHeader("Cache-Control", "no-store");
                    response.setHeader("Content-Security-Policy", "frame-ancestors 'self'");
                    return true;
                }
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json;charset=UTF-8");
                response.getWriter().write("{\"code\":40300,\"message\":\"无权访问该资源\",\"data\":null}");
                return false;
            }
        }).addPathPatterns("/", "/index.html", "/admin/monitor/**");
    }
}
