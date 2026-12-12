package com.ticket.common.core.exception;

import com.ticket.common.core.api.ResultCode;

/**
 * 未认证/凭证失效异常，网关与业务服务统一使用。
 */
public class UnauthorizedException extends BusinessException {

    public UnauthorizedException() {
        super(ResultCode.UNAUTHORIZED);
    }

    public UnauthorizedException(String message) {
        super(ResultCode.UNAUTHORIZED, message);
    }
}
