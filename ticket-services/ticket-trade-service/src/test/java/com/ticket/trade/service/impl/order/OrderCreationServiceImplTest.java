package com.ticket.trade.service.impl.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.order.OrderAdmissionContext;
import com.ticket.trade.entity.order.Order;
import com.ticket.trade.entity.order.OrderRequest;
import com.ticket.trade.mapper.order.OrderRequestMapper;
import com.ticket.trade.metrics.order.OrderMetrics;
import com.ticket.trade.repository.order.OrderDelayQueueRepository;
import com.ticket.trade.repository.order.OrderRepository;
import com.ticket.trade.service.order.OrderReservationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static com.ticket.trade.entity.order.OrderRequest.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderCreationServiceImplTest {
    private final OrderRepository orders = mock();
    private final OrderPersistenceService persistence = mock();
    private final OrderRequestMapper requests = mock();
    private final OrderReservationService reservation = mock();
    private final OrderAdmissionService admission = mock();
    private final OrderDelayQueueRepository queue = mock();
    private final SeatHold hold = mock();
    private final OrderCreationServiceImpl service = new OrderCreationServiceImpl(orders, persistence, requests,
            reservation, admission, queue, new ObjectMapper(), new SimpleMeterRegistry(), mock(OrderMetrics.class), hold);
    private final OrderCreateCommand command = new OrderCreateCommand(1L, 2L, 3L, 1, List.of(4L), "token",
            List.of("A"), "SPECIFIC", 5L);
    private final LocalDateTime now = LocalDateTime.now();
    private final Order order = new Order();
    private OrderRequest saved;

    private void capture() {
        when(requests.insert(any(OrderRequest.class))).thenAnswer(call -> {
            saved = call.getArgument(0);
            return 1;
        });
    }

    private void duplicate() {
        doThrow(new DuplicateKeyException("token")).when(requests).insert(any(OrderRequest.class));
        when(requests.findByToken(1L, "token")).thenReturn(Optional.of(saved));
        when(requests.findByNumber(saved.getOrderNumber())).thenReturn(Optional.of(saved));
    }

    private void busy() {
        capture();
        when(hold.occupied(command)).thenReturn(true);
        assertThatThrownBy(() -> service.create(command)).isInstanceOf(BusinessException.class).
                hasMessageContaining("预占");
        assertThat(saved.getState()).isEqualTo(FAILED);
        assertThat(saved.getFailureCode()).isEqualTo(ResultCode.CONFLICT.getCode());
        verify(requests, never()).transitionClaimed(any(), any(), any(), any());
        verifyNoInteractions(admission, reservation);
        duplicate();
    }

    @Test
    void recordsConflictInOneWriteAndPreservesReplayAndLegacyOrders() {
        busy();
        when(hold.occupied(command)).thenReturn(false);
        assertThat(service.create(command).getFailureCode()).isEqualTo(saved.getFailureCode());
        saved.setFingerprint("different");
        assertThatThrownBy(() -> service.create(command)).hasMessageContaining("clientToken");
        when(orders.findByClientToken(1L, "token")).thenReturn(Optional.of(order));
        assertThatThrownBy(() -> service.create(command)).hasMessageContaining("clientToken");
        when(requests.findByToken(1L, "token")).thenReturn(Optional.empty());
        assertThat(service.create(command)).isSameAs(order);
    }

    @Test
    void existingOrderAndLiveLeaseWinOverBusySeat() {
        busy();
        saved.setState(ADMITTING);
        saved.setFailureCode(null);
        saved.setNextAttemptAt(now.plusMinutes(1));
        assertThat(service.create(command).getOrderNumber()).isEqualTo(saved.getOrderNumber());
        saved.setState(CREATED);
        when(orders.findByOrderNumber(saved.getOrderNumber())).thenReturn(Optional.of(order));
        assertThat(service.create(command)).isSameAs(order);
        verifyNoInteractions(admission, reservation);
    }

    @Test
    void admissionOutcomesAndLostLease() {
        capture();
        for (var code : List.of(ResultCode.CAPTCHA_ERROR, ResultCode.TICKET_RISK_CHALLENGE_REQUIRED,
                ResultCode.SERVICE_UNAVAILABLE, ResultCode.CONFLICT)) {
            doThrow(new BusinessException(code)).when(admission).admit(any(), any(), any());
            assertThatThrownBy(() -> service.create(command)).isInstanceOf(BusinessException.class);
            String state = switch (code) {
                case CAPTCHA_ERROR, TICKET_RISK_CHALLENGE_REQUIRED -> CHALLENGED;
                case SERVICE_UNAVAILABLE -> ADMITTING;
                default -> FAILED;
            };
            verify(requests).transitionClaimed(same(saved), eq(state), any(), any());
        }
        doThrow(new IllegalStateException()).when(admission).admit(any(), any(), any());
        assertThatThrownBy(() -> service.create(command)).isInstanceOf(IllegalStateException.class);
        verify(requests).transitionClaimed(same(saved), eq(ADMITTING), isNull(), any());
        duplicate();
        saved.setState(CHALLENGED);
        assertThatThrownBy(() -> service.create(command)).isInstanceOf(BusinessException.class);
        var captcha = new OrderAdmissionContext("id", "code", null, null);
        assertThat(service.create(command, captcha).getOrderNumber()).isEqualTo(saved.getOrderNumber());
        when(requests.transitionClaimed(any(), any(), any(), any())).thenReturn(1);
        assertThatThrownBy(() -> service.create(command, captcha)).isInstanceOf(IllegalStateException.class);
        saved.setNextAttemptAt(now.minusSeconds(1));
        saved.setDeadlineAt(now.minusMinutes(1));
        service.create(command);
        verifyNoInteractions(reservation);
    }

    @Test
    void successfulCreationUsesOneBuyerSnapshotAndSchedulesTimeout() {
        capture();
        var buyers = List.of(mock(TicketUserDTO.class));
        when(admission.admit(any(), any(), any())).thenReturn(buyers);
        when(reservation.reserve(any(), eq(command), same(buyers))).thenReturn(order);
        when(persistence.completeLocal(any(), same(order))).thenReturn(Optional.of(order));
        order.setExpireAt(now.plusMinutes(1));
        order.setOrderNumber("created");
        assertThat(service.create(command, null)).isSameAs(order);
        verify(queue).schedule(eq("created"), anyLong());
        verify(admission, never()).reloadAdmittedBuyers(any(), any());
    }

    @Test
    void expiredLeaseWithQuotaResumesWithoutRepeatingAdmission() {
        busy();
        saved.setState(ADMITTING);
        when(requests.transitionClaimed(any(), any(), any(), any())).thenReturn(1);
        when(admission.hasReservation(any())).thenReturn(true);
        when(reservation.reserve(any(), any(), any())).thenReturn(order);
        service.create(command);
        verify(admission).reloadAdmittedBuyers(saved.getOrderNumber(), command);
        verify(admission, never()).admit(any(), any(), any());
    }

    @Test
    void inventoryFailureCompensatesOnlyAfterClaim() {
        busy();
        saved.setState(REQUESTED);
        service.create(command);
        verifyNoInteractions(reservation);
        when(requests.claim(any(), any(), any(), any())).thenReturn(1);
        when(reservation.reserve(any(), any(), any())).thenThrow(new BusinessException(ResultCode.SERVICE_UNAVAILABLE),
                new BusinessException(ResultCode.STOCK_NOT_ENOUGH), new BusinessException(ResultCode.STOCK_NOT_ENOUGH));
        assertThatThrownBy(() -> service.create(command)).isInstanceOf(BusinessException.class);
        service.create(command);
        verify(reservation, never()).release(any(), any());
        when(requests.transitionClaimed(any(), any(), any(), any())).thenReturn(1);
        assertThatThrownBy(() -> service.create(command)).isInstanceOf(BusinessException.class);
        verify(reservation).release(saved.getOrderNumber(), command);
        verify(requests).transition(any(), eq(COMPENSATING), eq(FAILED), eq(ResultCode.STOCK_NOT_ENOUGH.getCode()), any());
    }

    @Test
    void recoveryHandlesQuotaAndExpiry() {
        busy();
        String number = saved.getOrderNumber();
        saved.setState(ADMITTING);
        when(requests.findDue(eq(ADMITTING), any(), anyInt())).thenReturn(List.of(saved));
        when(admission.hasReservation(number)).thenReturn(false, true, true, false);
        service.retryRequests();
        verify(requests).transitionClaimed(same(saved), eq(ADMITTING), any(), any());
        service.retryRequests();
        verify(requests).transitionClaimed(same(saved), eq(REQUESTED), isNull(), any());
        saved.setDeadlineAt(now.minusSeconds(1));
        service.retryRequests();
        verify(requests).transitionClaimed(same(saved), eq(COMPENSATING), any(), any());
        service.retryRequests();
        verify(requests).transitionClaimed(same(saved), eq(FAILED), any(), any());
        saved.setState(REQUESTED);
        when(requests.findDue(eq(ADMITTING), any(), anyInt())).thenReturn(List.of());
        when(requests.findDue(eq(REQUESTED), any(), anyInt())).thenReturn(List.of(saved));
        when(requests.claim(any(), any(), any(), any())).thenReturn(1);
        service.retryRequests();
        verifyNoInteractions(reservation);
        saved.setDeadlineAt(now.plusMinutes(1));
        when(reservation.reserve(any(), any(), any())).thenThrow(new BusinessException(ResultCode.CONFLICT));
        when(requests.transitionClaimed(any(), any(), any(), any())).thenReturn(1);
        service.retryRequests();
        verify(reservation, never()).release(any(), any());
    }

    @Test
    void invalidSelectionCannotWriteRequests() {
        for (var ids : List.of(List.of(1L), List.of(1L, 1L))) {
            assertThatThrownBy(() -> service.create(new OrderCreateCommand(1L, 2L, 3L, 2, ids, "key"))).
                    isInstanceOf(BusinessException.class);
        }
        assertThatThrownBy(() -> service.create(new OrderCreateCommand(1L, 2L, 3L, 1, List.of(1L), "key", null, "bad"))).
                isInstanceOf(BusinessException.class);
        verifyNoInteractions(requests);
    }
}
