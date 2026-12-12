package com.ticket.pay.application.support;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;

/**
 * Feign 返回值处理。
 * 全局异常处理把业务异常编码在 Result.code 中并返回 HTTP 200，
 * Feign 不会自动抛异常，调用方必须检查 code，否则会把失败当成功。
 */
public final class RemoteResults {

    private RemoteResults() {
    }

    public static <T> T requireSuccess(Result<T> result) {
        if (result == null) {
            throw new BusinessException(ResultCode.SERVICE_UNAVAILABLE, "依赖服务无响应，请稍后重试");
        }
        if (!result.isSuccess()) {
            throw new BusinessException(result.code(), result.message());
        }
        return result.data();
    }
}
