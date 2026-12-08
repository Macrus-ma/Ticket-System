package com.ticket.common.core.exception;

import com.ticket.common.core.api.ResultCode;

/**
 * 资源不存在异常。
 */
public class NotFoundException extends BusinessException {

    public NotFoundException(String message) {
        super(ResultCode.NOT_FOUND, message);
    }

    public NotFoundException(ResultCode resultCode) {
        super(resultCode);
    }
}
