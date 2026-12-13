package com.ticket.common.core.exception;

import com.ticket.common.core.api.ResultCode;

/** 请求依赖不可用，客户端可以稍后重试。 */
public class ServiceUnavailableException extends BusinessException {

    public ServiceUnavailableException(String message) {
        super(ResultCode.SERVICE_UNAVAILABLE, message);
    }
}
