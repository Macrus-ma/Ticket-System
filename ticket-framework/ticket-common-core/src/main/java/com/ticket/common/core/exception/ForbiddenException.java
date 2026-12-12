package com.ticket.common.core.exception;

import com.ticket.common.core.api.ResultCode;

/**
 * 已登录但无权访问。
 */
public class ForbiddenException extends BusinessException {

    public ForbiddenException() {
        super(ResultCode.FORBIDDEN);
    }

    public ForbiddenException(String message) {
        super(ResultCode.FORBIDDEN, message);
    }
}
