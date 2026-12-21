package com.ticket.trade.service.impl.ticket;

import com.ticket.trade.config.ticket.TicketProperties;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.mapper.order.OrderItemMapper;
import com.ticket.trade.mapper.ticket.TicketMapper;
import com.ticket.trade.repository.order.OrderRepository;
import org.junit.jupiter.api.Test;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class TicketOrderReconcileServiceTest {

    @Test
    void scansEqualTimestampsInBatchesAndDoesNotLoadCompleteOrders() {
        for (int configured : List.of(100, 200, 201, 500)) {
            checkPages(configured, false);
        }
    }

    @Test
    void partialIssueIsReportedWithoutReissuingOrRefunding() {
        checkPages(100, true);
    }

    private void checkPages(int configured, boolean partial) {
        var settings = new TicketProperties();
        settings.getIssue().setReconcileBatchSize(configured);
        int pageSize = Math.min(200, configured);
        LocalDateTime paid = LocalDateTime.now().minusHours(2).withNano(0);
        List<Order> orders = IntStream.range(1000, 1501).
                mapToObj(id -> Order.builder().orderNumber(String.valueOf(id)).payTime(paid).build()).toList();
        var ticketQueries = new AtomicInteger();
        var itemQueries = new AtomicInteger();
        OrderRepository repository = stub(OrderRepository.class, (proxy, method, args) -> {
            assertThat(method.getName()).isEqualTo("scanPaid");
            assertThat(args[3]).isEqualTo(pageSize);
            int start = 0;
            if (args[2] != null) {
                assertThat(args[1]).isEqualTo(paid);
                start = Integer.parseInt(args[2].toString()) - 1000 + 1;
            }
            return orders.subList(start, Math.min(orders.size(), start + pageSize));
        });
        OrderItemMapper items = stub(OrderItemMapper.class, (proxy, method, args) -> {
            assertThat(method.getName()).isEqualTo("quantities");
            itemQueries.incrementAndGet();
            return ((List<?>) args[0]).stream().
                    map(id -> OrderItem.builder().orderNumber(id.toString()).
                            quantity(partial && "1401".equals(id) ? 2 : 1).build()).toList();
        });
        TicketMapper tickets = stub(TicketMapper.class, (proxy, method, args) -> {
            assertThat(method.getName()).isEqualTo("issuedOrderNumbers");
            ticketQueries.incrementAndGet();
            return args[0];
        });
        var service = new TicketOrderReconcileServiceImpl(repository, null, items, tickets,
                null, null, null, settings);
        var result = service.reconcileRecent();
        assertThat(result.scanned()).isEqualTo(501);
        assertThat(result.failed()).isEqualTo(partial ? 1 : 0);
        assertThat(result.issued()).isZero();
        assertThat(result.refundRequested()).isZero();
        assertThat(ticketQueries.get()).isEqualTo(configured == 100 ? 6 : 3);
        assertThat(itemQueries.get()).isEqualTo(ticketQueries.get());
    }

    private <T> T stub(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
}
