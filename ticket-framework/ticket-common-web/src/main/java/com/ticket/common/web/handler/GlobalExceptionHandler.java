package com.ticket.common.web.handler;

import com.ticket.common.core.api.Result;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.ForbiddenException;
import com.ticket.common.core.exception.ServiceUnavailableException;
import com.ticket.common.core.exception.UnauthorizedException;
import com.ticket.common.core.util.TraceUtils;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

/**
 * 全局异常处理。目标：
 * <ul>
 *     <li>业务异常返回可展示的中文提示；</li>
 *     <li>参数错误返回 400；</li>
 *     <li>未知异常记录完整堆栈并返回 500，绝不把内部信息泄露给前端。</li>
 * </ul>
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusinessException(BusinessException e) {
        HttpStatus status = switch (e) {
            case UnauthorizedException ignored -> HttpStatus.UNAUTHORIZED;
            case ForbiddenException ignored -> HttpStatus.FORBIDDEN;
            case ServiceUnavailableException ignored -> HttpStatus.SERVICE_UNAVAILABLE;
            default -> HttpStatus.OK;
        };
        return ResponseEntity.status(status).
                body(Result.fail(e.getCode(), e.getMessage(), TraceUtils.getTraceId()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, BindException.class})
    public ResponseEntity<Result<Void>> handleBindException(BindException e) {
        String message = e.getBindingResult().getFieldErrors().stream().
                findFirst().
                map(error -> error.getField() + " " + error.getDefaultMessage()).
                orElse(ResultCode.PARAM_INVALID.getMessage());
        return badRequest(message);
    }

    @ExceptionHandler(HandlerMethodValidationException.class)
    public ResponseEntity<Result<Void>> handleMethodValidationException(HandlerMethodValidationException e) {
        String message = e.getAllErrors().stream().
                findFirst().
                map(error -> error.getDefaultMessage()).
                orElse(ResultCode.PARAM_INVALID.getMessage());
        return badRequest(message);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    public ResponseEntity<Result<Void>> handleConstraintViolationException(ConstraintViolationException e) {
        String message = e.getConstraintViolations().stream().
                findFirst().
                map(violation -> violation.getMessage()).
                orElse(ResultCode.PARAM_INVALID.getMessage());
        return badRequest(message);
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MissingRequestHeaderException.class})
    public ResponseEntity<Result<Void>> handleMissingParameter(Exception e) {
        return badRequest("缺少必要的请求参数：" + e.getMessage());
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleMessageNotReadable(HttpMessageNotReadableException e) {
        log.warn("请求体解析失败 traceId={}", TraceUtils.getTraceId(), e);
        return badRequest(ResultCode.REQUEST_BODY_ERROR.getMessage());
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleException(Exception e) {
        log.error("未处理的系统异常 traceId={}", TraceUtils.getTraceId(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).
                body(Result.fail(ResultCode.INTERNAL_ERROR.getCode(), ResultCode.INTERNAL_ERROR.getMessage(),
                        TraceUtils.getTraceId()));
    }

    private ResponseEntity<Result<Void>> badRequest(String message) {
        return ResponseEntity.badRequest().
                body(Result.fail(ResultCode.PARAM_INVALID.getCode(), message, TraceUtils.getTraceId()));
    }
}
