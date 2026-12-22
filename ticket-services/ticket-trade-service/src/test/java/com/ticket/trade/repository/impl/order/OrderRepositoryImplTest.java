package com.ticket.trade.repository.impl.order;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderItem;
import com.ticket.trade.entity.order.OrderTicketUser;
import com.ticket.trade.mapper.order.OrderItemMapper;
import com.ticket.trade.mapper.order.OrderMapper;
import com.ticket.trade.mapper.order.OrderTicketUserMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderRepositoryImplTest {
    private final OrderMapper mapper = mock();
    private final OrderItemMapper items = mock();
    private final OrderTicketUserMapper tickets = mock();
    private final OrderRepositoryImpl repository = new OrderRepositoryImpl(items, tickets) {
        {
            baseMapper = mapper;
        }
    };
    private final LocalDateTime now = LocalDateTime.now();

    @BeforeAll
    static void mappings() {
        var builder = new MapperBuilderAssistant(new MybatisConfiguration(), "test");
        builder.setCurrentNamespace(OrderMapper.class.getName());
        TableInfoHelper.initTableInfo(builder, Order.class);
    }

    @Test
    void onlyLoadsDetailsOnTokenHit() {
        for (String token : List.of("", "  ")) {
            assertThatThrownBy(() -> repository.findByClientToken(1L, token)).isInstanceOf(BusinessException.class);
        }
        assertThatThrownBy(() -> repository.findByClientToken(null, "key")).isInstanceOf(BusinessException.class);
        assertThatThrownBy(() -> repository.findByClientToken(1L, null)).isInstanceOf(BusinessException.class);
        when(mapper.selectOne(any())).thenAnswer(call -> {
            var query = (com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<?>) call.getArgument(0);
            assertThat(query.getSqlSelect()).isEqualTo("order_number");
            assertThat(query.getSqlSegment()).contains("user_id", "client_token");
            return null;
        });
        assertThat(repository.findByClientToken(1L, "key")).isEmpty();
        verifyNoInteractions(items, tickets);
        Order projection = new Order();
        projection.setOrderNumber("N");
        Order full = new Order();
        full.setOrderNumber("N");
        full.setId(7L);
        var item = new OrderItem();
        var buyer = new OrderTicketUser();
        full.setItems(List.of(item));
        full.setTickets(List.of(buyer));
        assertThat(repository.save(full)).isTrue();
        assertThat(item.getOrderNumber()).isEqualTo("N");
        assertThat(buyer.getOrderId()).isEqualTo(7L);
        doReturn(projection, full).when(mapper).selectOne(any());
        when(items.selectList(any())).thenReturn(List.of(item));
        when(tickets.selectList(any())).thenReturn(List.of(buyer));
        assertThat(repository.findByClientToken(1L, "key")).containsSame(full);
        assertThat(full.getItems()).containsExactly(item);
        assertThat(full.getTickets()).containsExactly(buyer);
    }

    @Test
    void supportsCursorReadsAndEmptyBatches() {
        assertThat(repository.findLatestByUserId(1L)).isEmpty();
        assertThat(repository.findStatusByOrderNumber("n")).isEmpty();
        assertThat(repository.lockByOrderNumber("n")).isEmpty();
        assertThat(repository.findCreatedBetween(now.minusHours(1), now, now, "n", 20)).isEmpty();
        assertThat(repository.findPaidAfter(now, now, "n", 10)).isEmpty();
        assertThat(repository.scanPaid(null, now, null, 20)).isEmpty();
        assertThat(repository.loadPaidOrders(List.of())).isEmpty();
        assertThat(repository.loadPaidOrders(List.of("n"))).isEmpty();
        when(mapper.selectPage(any(Page.class), any())).thenReturn(new Page<>());
        assertThat(repository.pageByUserId(1L, null, 1, 10)).isNotNull();
        assertThat(repository.pageByUserId(1L, 1, 1, 10)).isNotNull();
        verifyNoInteractions(items, tickets);
        when(mapper.findExpired(now, 5)).thenReturn(List.of("n"));
        assertThat(repository.findExpired(now, 5)).containsExactly("n");
    }

    @Test
    void conditionalUpdatesRequireAffectedRow() {
        when(mapper.cancelExpired("n", now)).thenReturn(1, 0);
        when(mapper.cancelByOrderNumber("n", now)).thenReturn(1, 0);
        when(mapper.payByOrderNumber("n", now)).thenReturn(1, 0);
        when(mapper.refundByOrderNumber("n")).thenReturn(1, 0);
        when(mapper.applyRefund("n", 1, 2, BigDecimal.ONE, 1)).thenReturn(1, 0);
        when(mapper.applyChangeSupplement("n", BigDecimal.ONE)).thenReturn(1, 0);
        when(mapper.applyChangeRefund("n", BigDecimal.ONE)).thenReturn(1, 0);
        for (boolean changed : List.of(true, false)) {
            assertThat(repository.cancelExpired("n", now)).isEqualTo(changed);
            assertThat(repository.cancel("n", now)).isEqualTo(changed);
            assertThat(repository.markPaid("n", now)).isEqualTo(changed);
            assertThat(repository.markRefunded("n")).isEqualTo(changed);
            assertThat(repository.applyRefund("n", 1, 2, BigDecimal.ONE, 1)).isEqualTo(changed);
            assertThat(repository.applyChangeSupplement("n", BigDecimal.ONE)).isEqualTo(changed);
            assertThat(repository.applyChangeRefund("n", BigDecimal.ONE)).isEqualTo(changed);
        }
    }
}
