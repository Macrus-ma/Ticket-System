package com.ticket.common.core.context;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.common.core.exception.UnauthorizedException;
import org.slf4j.MDC;

/**
 * 用户上下文。只在请求线程内使用；异步线程池必须显式传递用户信息，禁止跨线程依赖 ThreadLocal。
 */
public final class UserContext {

    private static final ThreadLocal<CurrentUser> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(CurrentUser user) {
        HOLDER.set(user);
        if (user != null) {
            MDC.put(CommonConstants.MDC_USER_ID, String.valueOf(user.userId()));
        }
    }

    public static CurrentUser get() {
        return HOLDER.get();
    }

    public static Long getUserId() {
        CurrentUser user = HOLDER.get();
        return user == null ? null : user.userId();
    }

    public static Long requireUserId() {
        Long userId = getUserId();
        if (userId == null) {
            throw new UnauthorizedException(ResultCode.UNAUTHORIZED.getMessage());
        }
        return userId;
    }

    public static boolean isAdmin() {
        CurrentUser user = HOLDER.get();
        return user != null && user.isAdmin();
    }

    public static void requireAdmin() {
        if (!isAdmin()) {
            throw new ForbiddenException("管理端接口需要 ADMIN 角色");
        }
    }

    public static String getTraceId() {
        CurrentUser user = HOLDER.get();
        return user == null ? MDC.get(CommonConstants.MDC_TRACE_ID) : user.traceId();
    }

    public static void clear() {
        HOLDER.remove();
        MDC.remove(CommonConstants.MDC_USER_ID);
    }
}
