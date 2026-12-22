package com.ticket.trade.service.impl.order;

import com.ticket.api.order.dto.OrderCreateCommand;
import com.ticket.api.program.enums.SeatMode;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/** 仅拦截同时争抢指定座位的请求。租约丢失或 Redis 不可用时仍由库存库裁决。 */
@Component
public class SeatHold {

    private static final RedisScript<Long> CLAIM = RedisScript.of(
            new ClassPathResource("lua/seat_hold_claim.lua"), Long.class);

    private static final RedisScript<Long> RELEASE = RedisScript.of(
            new ClassPathResource("lua/seat_hold_release.lua"), Long.class);

    private final StringRedisTemplate redis;
    private final MeterRegistry metrics;
    private final boolean enabled;
    private final boolean precheckEnabled;

    public SeatHold(StringRedisTemplate redis, MeterRegistry metrics,
                    @Value("${ticket.order.seat-hold-enabled:true}") boolean enabled,
                    @Value("${ticket.order.seat-precheck-enabled:true}") boolean precheckEnabled) {
        this.redis = redis;
        this.metrics = metrics;
        this.enabled = enabled;
        this.precheckEnabled = precheckEnabled;
    }

    // 仅提前排除已有持有人的请求，未命中时仍须校验购票人并用 Lua 原子预占。
    boolean occupied(OrderCreateCommand command) {
        if (!precheckEnabled || !applies(command)) {
            return false;
        }
        try {
            Long count = metrics.timer("ticket.order.create.precheck").
                    record(() -> redis.countExistingKeys(keys(command)));
            boolean busy = count != null && count > 0;
            metrics.counter("ticket.order.seat.precheck", "result", busy ? "busy" : "free").increment();
            return busy;
        } catch (DataAccessException unavailable) {
            metrics.counter("ticket.order.seat.precheck", "result", "fallback").increment();
            return false;
        }
    }

    void claim(String number, OrderCreateCommand command) {
        if (!applies(command)) {
            return;
        }
        try {
            Long result = metrics.timer("ticket.order.create.claim").
                    record(() -> redis.execute(CLAIM, keys(command), number, "15"));
            if (Long.valueOf(0).equals(result)) {
                metrics.counter("ticket.order.seat.hold", "result", "busy").increment();
                throw new BusinessException(ResultCode.CONFLICT, "所选座位正在被其他用户预占，请稍后重新选座");
            }
        } catch (DataAccessException unavailable) {
            metrics.counter("ticket.order.seat.hold", "result", "fallback").increment();
        }
    }

    void release(String number, OrderCreateCommand command) {
        if (!applies(command)) {
            return;
        }
        try {
            redis.execute(RELEASE, keys(command), number);
        } catch (DataAccessException unavailable) {
            // 到期自动清理，不覆盖真实扣座结果。
            metrics.counter("ticket.order.seat.hold", "result", "release_error").increment();
        }
    }

    private boolean applies(OrderCreateCommand command) {
        return enabled && SeatMode.SPECIFIC.name().equals(command.seatMode());
    }

    private List<String> keys(OrderCreateCommand command) {
        // 与库存表一致，以票档和座位号定位。同票档所有座位在 Redis Cluster 同槽。
        String prefix = "ticket:order:seat-hold:{" + command.categoryId() + "}:";
        return command.seatNos().stream().map(seat -> prefix + seat).toList();
    }
}
