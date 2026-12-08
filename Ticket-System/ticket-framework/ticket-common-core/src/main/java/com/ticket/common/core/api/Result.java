package com.ticket.common.core.api;

import java.io.Serializable;

/**
 * 统一响应体。所有 HTTP 接口（包括网关错误响应）都使用该结构，便于前端统一处理。
 *
 * @param code    0 表示成功，其余为业务/系统错误码
 * @param message 可直接展示给用户的提示
 * @param data    业务数据
 * @param traceId 链路追踪 ID，便于排障
 */
public record Result<T>(int code, String message, T data, String traceId) implements Serializable {

    public static final int SUCCESS_CODE = 0;

    public static <T> Result<T> ok() {
        return new Result<>(SUCCESS_CODE, "成功", null, null);
    }

    public static <T> Result<T> ok(T data) {
        return new Result<>(SUCCESS_CODE, "成功", data, null);
    }

    public static <T> Result<T> ok(T data, String traceId) {
        return new Result<>(SUCCESS_CODE, "成功", data, traceId);
    }

    public static <T> Result<T> fail(ResultCode resultCode) {
        return new Result<>(resultCode.getCode(), resultCode.getMessage(), null, null);
    }

    public static <T> Result<T> fail(ResultCode resultCode, String message) {
        return new Result<>(resultCode.getCode(), message, null, null);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null, null);
    }

    public static <T> Result<T> fail(int code, String message, String traceId) {
        return new Result<>(code, message, null, traceId);
    }

    public boolean isSuccess() {
        return code == SUCCESS_CODE;
    }
}
