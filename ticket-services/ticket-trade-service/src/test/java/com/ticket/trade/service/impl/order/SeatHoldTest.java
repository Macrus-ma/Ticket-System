package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.program.client.ProgramClient;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.StockDeductResult;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.api.user.dto.TicketUserDTO;
import com.ticket.common.core.api.Result;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.order.OrderAdmissionContext;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.repository.ticket.QuotaRepository;
import com.ticket.trade.rule.ticket.IdNumberHasher;
import com.ticket.trade.service.ticket.PurchaseAdmissionService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SeatHoldTest {

    private final SimpleMeterRegistry metrics = new SimpleMeterRegistry();
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final SeatHold hold = new SeatHold(redis, metrics, true, true);
    private final OrderTicketUserService users = mock(OrderTicketUserService.class);
    private final PurchaseAdmissionService purchase = mock(PurchaseAdmissionService.class);
    private final QuotaRepository quotas = mock(QuotaRepository.class);
    private final IdNumberHasher hasher = mock(IdNumberHasher.class);
    private final OrderAdmissionService admission = new OrderAdmissionService(
            users, purchase, quotas, hasher, metrics, hold, 10);
    private final ProgramClient program = mock(ProgramClient.class);
    private final OrderReservationServiceImpl stock = new OrderReservationServiceImpl(program, admission, hold);
    private final OrderCreateCommand order = command("SPECIFIC", 5L);
    private final List<TicketUserDTO> buyers = List.of(new TicketUserDTO(4L, 1L, "A", 1, "sample", null));
    private final List<String> keys = List.of("ticket:order:seat-hold:{3}:A");
    private final SeatDTO seat = new SeatDTO(6L, "A", 1, 2, "南", BigDecimal.TEN, 0);

    @Test
    void precheckOnlyReadsSelectedSeatsAndFallsBackOnRedisFailure() {
        assertThat(new SeatHold(redis, metrics, true, false).occupied(order)).isFalse();
        assertThat(hold.occupied(command("AUTO", null))).isFalse();
        verifyNoInteractions(redis);

        when(redis.countExistingKeys(keys)).thenReturn(1L, 0L, null).
                thenThrow(new RedisConnectionFailureException("offline"));
        assertThat(hold.occupied(order)).isTrue();
        assertThat(hold.occupied(order)).isFalse();
        assertThat(hold.occupied(order)).isFalse();
        assertThat(hold.occupied(order)).isFalse();
        verify(redis, times(4)).countExistingKeys(keys);
        verifyNoMoreInteractions(redis);
        assertThat(metrics.get("ticket.order.create.precheck").timer().count()).isEqualTo(4);
        assertThat(metrics.get("ticket.order.seat.precheck").tag("result", "fallback").counter().count()).
                isEqualTo(1);
    }

    private OrderCreateCommand command(String mode, Long show) {
        return new OrderCreateCommand(1L, 2L, 3L, 1, List.of(4L), "token",
                mode.equals("SPECIFIC") ? List.of("A") : List.of(), mode, show);
    }

    @Test
    void contentionStopsBeforeQuotaWithoutReleasingWinner() {
        when(users.loadTicketUsers(1L, List.of(4L))).thenReturn(buyers);
        when(redis.execute(any(RedisScript.class), eq(keys), eq("n"), eq("15"))).thenReturn(0L);
        assertThatThrownBy(() -> admission.admit("n", order, null)).
                isInstanceOf(BusinessException.class).hasMessageContaining("预占");
        verifyNoInteractions(purchase);
        verify(redis, never()).execute(any(RedisScript.class), eq(keys), eq("n"));
    }

    @Test
    void rejectedAdmissionReleasesOnlyOwnKeys() {
        when(users.loadTicketUsers(1L, List.of(4L))).thenReturn(buyers);
        when(redis.execute(any(RedisScript.class), eq(keys), eq("n"), eq("15"))).thenReturn(1L);
        when(purchase.admit(any())).thenThrow(new IllegalStateException("challenge"));
        assertThatThrownBy(() -> admission.admit("n", order, OrderAdmissionContext.empty())).
                hasMessage("challenge");
        verify(redis).execute(any(RedisScript.class), eq(keys), eq("n"));
    }

    @Test
    void unavailableRedisDoesNotBypassQuotaOrMaskStockFailure() {
        when(users.loadTicketUsers(1L, List.of(4L))).thenReturn(buyers);
        var offline = new RedisConnectionFailureException("offline");
        when(redis.execute(any(RedisScript.class), eq(keys), eq("n"), eq("15"))).thenThrow(offline);
        when(redis.execute(any(RedisScript.class), eq(keys), eq("n"))).thenThrow(offline);
        assertThat(admission.admit("n", order, null)).isEqualTo(buyers);
        verify(purchase).admit(any());
        when(program.getProgram(2L)).thenReturn(Result.ok(mock(ProgramDTO.class)));
        when(program.deductStock(any())).thenThrow(new IllegalStateException("stock"));
        assertThatThrownBy(() -> stock.reserve("n", order, buyers)).hasMessage("stock");
        assertThat(metrics.get("ticket.order.seat.hold").tag("result", "release_error").counter().count()).
                isEqualTo(1);
    }

    @Test
    void databaseSnapshotWinsAndTemporaryHoldEnds() {
        var show = mock(ProgramDTO.class);
        when(show.title()).thenReturn("演出");
        when(show.venueName()).thenReturn("剧场");
        when(program.getProgram(2L)).thenReturn(Result.ok(show));
        when(program.deductStock(any())).thenReturn(Result.ok(new StockDeductResult(
                "n", 3L, BigDecimal.TEN, BigDecimal.TEN, 0, List.of(seat),
                SeatMode.SPECIFIC, 5L, LocalDateTime.now(), "普通")));
        assertThat(stock.reserve("n", order, buyers).getTotalAmount()).isEqualByComparingTo("10");
        verify(redis).execute(any(RedisScript.class), eq(keys), eq("n"));
        doThrow(new IllegalStateException("quota")).when(purchase).release("n");
        when(program.releaseStock(any())).thenReturn(Result.ok());
        stock.release("n", order);
        verify(program).releaseStock(any());
    }

    @Test
    void otherModesAndDisabledGateLeaveRedisUntouched() {
        SeatHold disabled = new SeatHold(redis, metrics, false, true);
        disabled.claim("n", order);
        disabled.release("n", order);
        hold.claim("n", command("AUTO", null));
        hold.release("n", command("NONE", null));
        verifyNoInteractions(redis);
        assertThat(OrderReservationServiceImpl.buildTicketSnapshots(buyers, null, SeatMode.NONE)).hasSize(1);
        assertThatThrownBy(() -> OrderReservationServiceImpl.buildTicketSnapshots(buyers, null, SeatMode.AUTO)).
                isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> OrderReservationServiceImpl.buildTicketSnapshots(buyers, List.of(), SeatMode.SPECIFIC)).
                isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recoveryChecksBuyerIdentityOwnershipShowAndExpiry() {
        var valid = QuotaHolder.builder().
                ticketUserId(4L).userId(1L).programId(2L).showTimeId(5L).
                holderName("A").idType(1).idHash("hash").
                state(QuotaHolder.STATE_HELD).expireAt(LocalDateTime.now().plusMinutes(1)).build();
        when(hasher.hash("sample")).thenReturn("hash");
        when(users.loadTicketUsers(1L, List.of(4L))).thenReturn(buyers);
        assertThat(admission.hasReservation("n")).isFalse();
        assertThatThrownBy(() -> admission.reloadAdmittedBuyers("n", order)).
                isInstanceOf(BusinessException.class);
        when(quotas.findByOrderNumber("n")).thenReturn(List.of(valid));
        assertThat(admission.hasReservation("n")).isTrue();
        assertThat(admission.reloadAdmittedBuyers("n", order)).isEqualTo(buyers);
        assertThat(admission.reloadAdmittedBuyers("n", command("NONE", null))).isEqualTo(buyers);
        for (QuotaHolder invalid : List.of(
                valid.toBuilder().ticketUserId(9L).build(),
                valid.toBuilder().userId(9L).build(),
                valid.toBuilder().programId(9L).build(),
                valid.toBuilder().showTimeId(9L).build(),
                valid.toBuilder().state(QuotaHolder.STATE_RELEASED).build(),
                valid.toBuilder().expireAt(null).build(),
                valid.toBuilder().expireAt(LocalDateTime.now().minusMinutes(1)).build(),
                valid.toBuilder().holderName("B").build(),
                valid.toBuilder().idType(2).build(),
                valid.toBuilder().idHash("different").build())) {
            when(quotas.findByOrderNumber("n")).thenReturn(List.of(invalid));
            assertThatThrownBy(() -> admission.reloadAdmittedBuyers("n", order)).
                    isInstanceOf(BusinessException.class).hasMessageContaining("已变化");
        }
    }
}
