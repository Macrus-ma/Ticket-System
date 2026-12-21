package com.ticket.trade.support;

import com.ticket.trade.entity.order.OrderRefundLedger;
import com.ticket.trade.mapper.order.OrderRefundLedgerMapper;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/** 两套结算测试共用同一份内存台账，仅提供退款服务用到的 Mapper 操作。 */
public final class InMemoryRefundLedger {

    private final List<OrderRefundLedger> entries = new ArrayList<>();

    public OrderRefundLedgerMapper mapper() {
        Class<OrderRefundLedgerMapper> type = OrderRefundLedgerMapper.class;
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> switch (method.getName()) {
                    case "findByTicketRefundNo" -> findById((String) arguments[1]);
                    case "insert" -> {
                        entries.add((OrderRefundLedger) arguments[0]);
                        yield 1;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                }));
    }

    public Optional<OrderRefundLedger> findById(String businessNumber) {
        return entries.stream().
                filter(entry -> entry.getTicketRefundNo().equals(businessNumber)).
                findFirst();
    }

    public List<OrderRefundLedger> all() {
        return List.copyOf(entries);
    }
}
