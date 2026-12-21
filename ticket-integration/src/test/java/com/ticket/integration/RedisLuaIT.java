package com.ticket.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Redis Lua 脚本集成测试：直接对容器内 Redis 执行库存/座位扣减脚本，
 * 验证“扣减失败时保留库存与座位归属”的边界行为，不启动完整服务栈。
 */
class RedisLuaIT {

    @Test
    @DisplayName("扣减被拒绝时保留库存与座位归属")
    void preservesStockAndSeatOwnershipWhenDeductionIsRejected() throws Exception {
        try (var redis = new GenericContainer<>("redis:7.4").withExposedPorts(6379)) {
            redis.start();
            verifyLuaScripts(redis);
            verifySeatHold(redis);
        }
    }

    private void verifySeatHold(GenericContainer<?> redis) throws Exception {
        Path lua = TicketStack.ROOT.resolve("ticket-services/ticket-trade-service/src/main/resources/lua");
        String claim = "/tmp/seat_hold_claim.lua";
        String release = "/tmp/seat_hold_release.lua";
        redis.copyFileToContainer(MountableFile.forHostPath(lua.resolve("seat_hold_claim.lua")), claim);
        redis.copyFileToContainer(MountableFile.forHostPath(lua.resolve("seat_hold_release.lua")), release);
        String a = "seat:{1}:A";
        String b = "seat:{1}:B";
        assertThat(command(redis, "--eval", claim, b, ",", "first", "15")).isEqualTo("1");
        assertThat(command(redis, "--eval", claim, b, ",", "first", "15")).isEqualTo("1");
        assertThat(command(redis, "--eval", claim, a, b, ",", "second", "15")).isEqualTo("0");
        assertThat(command(redis, "EXISTS", a)).isEqualTo("0");
        assertThat(Long.parseLong(command(redis, "PTTL", b))).isBetween(1L, 15000L);
        // 模拟旧订单租约过期，新订单取得两座之后，旧请求才执行清理。
        command(redis, "PEXPIRE", b, "0");
        assertThat(command(redis, "--eval", claim, a, b, ",", "second", "15")).isEqualTo("1");
        command(redis, "--eval", release, b, ",", "first");
        assertThat(command(redis, "GET", b)).isEqualTo("second");
        command(redis, "--eval", release, a, b, ",", "second");
        assertThat(command(redis, "EXISTS", a, b)).isEqualTo("0");
    }

    private void verifyLuaScripts(GenericContainer<?> redis) throws Exception {
        Path lua = TicketStack.ROOT.resolve("ticket-services/ticket-program-service/src/main/resources/lua");
        redis.copyFileToContainer(MountableFile.forHostPath(lua.resolve("stock_deduct.lua")), "/tmp/stock_deduct.lua");
        redis.copyFileToContainer(MountableFile.forHostPath(lua.resolve("seat_deduct.lua")), "/tmp/seat_deduct.lua");
        assertThat(command(redis, "--eval", "/tmp/stock_deduct.lua", "it:stock", ",", "2001", "1")).isEqualTo("-2");
        command(redis, "HSET", "it:stock", "2001", "2");
        assertThat(command(redis, "--eval", "/tmp/stock_deduct.lua", "it:stock", ",", "2001", "3")).isEqualTo("-1");
        assertThat(command(redis, "HGET", "it:stock", "2001")).isEqualTo("2");
        command(redis, "HSET", "it:seats", "A-01", "11001|1|1|Test|680");
        assertThat(command(redis, "--eval", "/tmp/seat_deduct.lua", "it:seats", "it:locks", "it:sold", "it:stock",
                ",", "order-one", "2001", "1", "SPECIFIC", "A-01")).startsWith("0");
        assertThat(command(redis, "--eval", "/tmp/seat_deduct.lua", "it:seats", "it:locks", "it:sold", "it:stock",
                ",", "order-two", "2001", "1", "SPECIFIC", "A-01")).startsWith("-2");
        assertThat(command(redis, "HGET", "it:stock", "2001")).isEqualTo("1");
        assertThat(command(redis, "HGET", "it:locks", "A-01")).startsWith("order-one|");
    }

    private String command(GenericContainer<?> redis, String... args) throws Exception {
        var command = new ArrayList<>(List.of("redis-cli", "--raw"));
        command.addAll(List.of(args));
        var result = redis.execInContainer(command.toArray(String[]::new));
        assertThat(result.getExitCode()).as(result.getStderr()).isZero();
        return result.getStdout().strip();
    }
}
