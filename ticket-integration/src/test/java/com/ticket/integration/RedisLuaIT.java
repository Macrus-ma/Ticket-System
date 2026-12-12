package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RedisLuaIT {
    @Test
    void preservesStockAndSeatOwnershipWhenDeductionIsRejected() throws Exception {
        try (var redis = new GenericContainer<>("redis:7.4").withExposedPorts(6379)) {
            redis.start();
            verifyLuaScripts(redis);
        }
    }

    private void verifyLuaScripts(GenericContainer<?> redis) throws Exception {
        Path lua = TicketStack.ROOT.resolve("ticket-services/ticket-program-service/src/main/resources/lua");
        redis.copyFileToContainer(MountableFile.forHostPath(lua.resolve("stock_deduct.lua")), "/tmp/stock_deduct.lua");
        redis.copyFileToContainer(MountableFile.forHostPath(lua.resolve("seat_deduct.lua")), "/tmp/seat_deduct.lua");
        assertEquals("-2", command(redis, "--eval", "/tmp/stock_deduct.lua", "it:stock", ",", "2001", "1"));
        command(redis, "HSET", "it:stock", "2001", "2");
        assertEquals("-1", command(redis, "--eval", "/tmp/stock_deduct.lua", "it:stock", ",", "2001", "3"));
        assertEquals("2", command(redis, "HGET", "it:stock", "2001"));
        command(redis, "HSET", "it:seats", "A-01", "11001|1|1|Test|680");
        assertTrue(command(redis, "--eval", "/tmp/seat_deduct.lua", "it:seats", "it:locks", "it:sold", "it:stock",
                ",", "order-one", "2001", "1", "SPECIFIC", "A-01").startsWith("0"));
        assertTrue(command(redis, "--eval", "/tmp/seat_deduct.lua", "it:seats", "it:locks", "it:sold", "it:stock",
                ",", "order-two", "2001", "1", "SPECIFIC", "A-01").startsWith("-2"));
        assertEquals("1", command(redis, "HGET", "it:stock", "2001"));
        assertTrue(command(redis, "HGET", "it:locks", "A-01").startsWith("order-one|"));
    }

    private String command(GenericContainer<?> redis, String... args) throws Exception {
        var command = new ArrayList<>(List.of("redis-cli", "--raw"));
        command.addAll(List.of(args));
        var result = redis.execInContainer(command.toArray(String[]::new));
        assertEquals(0, result.getExitCode(), result::getStderr);
        return result.getStdout().strip();
    }
}
