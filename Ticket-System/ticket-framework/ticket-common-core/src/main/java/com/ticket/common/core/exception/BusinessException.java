package com.ticket.common.core.exception;

import com.ticket.common.core.api.ResultCode;

/**
 * 业务异常。只用于“可预期的业务失败”，必须携带可展示给用户的中文提示。
 * 系统级异常请直接抛出运行时异常，由全局异常处理器兜底并记录日志。
 */
public class BusinessException extends RuntimeException {

    private final int code;

    public BusinessException(ResultCode resultCode) {
        super(resultCode.getMessage());
        this.code = resultCode.getCode();
    }

    public BusinessException(ResultCode resultCode, String message) {
        super(message);
        this.code = resultCode.getCode();
    }

    public BusinessException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
