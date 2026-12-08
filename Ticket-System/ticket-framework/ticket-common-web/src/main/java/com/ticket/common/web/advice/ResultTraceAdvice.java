package com.ticket.common.web.advice;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.util.TraceUtils;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 统一给成功响应填充 traceId，前端报错时可把 traceId 反馈给运维。
 */
@RestControllerAdvice
public class ResultTraceAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends org.springframework.http.converter.HttpMessageConverter<?>> converterType) {
        return Result.class.isAssignableFrom(returnType.getParameterType())
                || returnType.getContainingClass().getPackageName().startsWith("com.ticket");
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class<? extends org.springframework.http.converter.HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof Result<?> result) {
            if (result.traceId() != null) {
                return result;
            }
            return new Result<>(result.code(), result.message(), result.data(), TraceUtils.getTraceId());
        }
        return body;
    }
}
