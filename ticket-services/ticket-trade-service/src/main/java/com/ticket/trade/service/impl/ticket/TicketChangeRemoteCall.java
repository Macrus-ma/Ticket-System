package com.ticket.trade.service.impl.ticket;

import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.exception.BusinessException;

import java.util.function.Supplier;

/** 将依赖服务的明确业务拒绝和结果未知的调用异常保留下来，由各改签阶段选择补偿或重试。 */
record TicketChangeRemoteCall<T>(T value, RuntimeException error) {

    static <T> TicketChangeRemoteCall<T> invoke(Supplier<Result<T>> call) {
        try {
            return new TicketChangeRemoteCall<>(RemoteResults.requireSuccess(call.get()), null);
        } catch (RuntimeException e) {
            return new TicketChangeRemoteCall<>(null, e);
        }
    }

    boolean succeeded() {
        return error == null;
    }

    boolean businessRejected() {
        return error instanceof BusinessException;
    }
}
