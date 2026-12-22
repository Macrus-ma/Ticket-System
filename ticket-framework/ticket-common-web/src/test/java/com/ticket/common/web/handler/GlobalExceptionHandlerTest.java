package com.ticket.common.web.handler;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.*;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    void preservesBusinessCodeAndTransportStatus() {
        check(new UnauthorizedException("登录失效"), 401);
        check(new ForbiddenException(), 403);
        check(new ServiceUnavailableException("会话不可用"), 503);
        check(new BusinessException(ResultCode.CONFLICT, "重复操作"), 200);
    }

    @Test
    void internalErrorReturnsSafeMessageInsteadOfTraceId() {
        var response = handler.handleException(new IllegalStateException("数据库连接失败"));

        assertEquals(500, response.getStatusCode().value());
        assertEquals(ResultCode.INTERNAL_ERROR.getCode(), response.getBody().code());
        assertEquals(ResultCode.INTERNAL_ERROR.getMessage(), response.getBody().message());
    }

    private void check(BusinessException error, int status) {
        var response = handler.handleBusinessException(error);
        assertEquals(status, response.getStatusCode().value());
        assertEquals(error.getCode(), response.getBody().code());
    }
}
