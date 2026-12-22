package com.ticket.integration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import static com.ticket.integration.CommerceIT.*;
import static org.assertj.core.api.Assertions.assertThat;

class SeatContentionIT {
    @TempDir
    Path work;

    @Test
    @EnabledIfSystemProperty(named = "ticket.benchmark.seat", matches = "[ABCDT](,[ABCDT])*")
    void race() throws Exception {
        Path reports = Files.createDirectories(Path.of("target", "seat", System.getProperty("ticket.benchmark.label", "run")));
        List<String> quotas = List.of("--ticket.ticket.quota.max-per-account=100000",
                "--ticket.ticket.quota.max-per-id=100000");
        try (TicketStack stack = new TicketStack(work)) {
            stack.start(true, false, Map.of("trade", quotas));
            update(stack, "UPDATE ticket_program.d_program_show_time SET show_time=DATE_ADD(NOW(), INTERVAL 14 DAY) WHERE id=3001");
            update(stack, "UPDATE ticket_order_0.d_risk_rule SET enabled=0");
            List<Buyer> buyers = new ArrayList<>();
            try (var pool = Executors.newFixedThreadPool(6)) {
                // 保留一个未选购票人，验证批量接口确实减少返回和解密的行数。
                var jobs = IntStream.range(0, 500).mapToObj(n -> pool.submit(() -> {
                    Buyer buyer = register(stack, n);
                    stack.post("gateway", "/api/user/ticket-users", buyer.token(), Map.of(
                            "name", "Extra " + n, "idType", 2, "idNumber", "EX" + String.format("%08d", n))).data();
                    return buyer;
                })).toList();
                for (var job : jobs) {
                    buyers.add(job.get());
                }
            }
            assertThat(buyers).extracting(Buyer::ticketUserId).doesNotHaveDuplicates();
            System.out.println("Registered " + buyers.size() + " independent buyers");
            int category = 61000;
            List<String> failures = new ArrayList<>();
            for (String variant : System.getProperty("ticket.benchmark.seat").split(",")) {
                System.out.println("Starting " + variant + " at " + java.time.Instant.now());
                String build = variant.equals("D") ? "C" : variant;
                var args = new ArrayList<>(quotas);
                args.add("--ticket.sharding.maximum-pool-size=" + (variant.equals("D") ? 20 : 10));
                // T 直接使用本次构建的服务，避免诊断时误用对照实验的旧 JAR。
                Path jar = variant.equals("T") ? null :
                        TicketStack.ROOT.resolve(".check/seat/" + build + "/ticket-trade-service-1.0.0.jar");
                stack.restartTrade(jar, args);
                SeatRace.run(stack, buyers.subList(0, 5), category++, 5, null);
                for (int n : List.of(20, 500)) {
                    Path file = reports.resolve(category + "-" + variant + "-" + n + ".json");
                    try {
                        SeatRace.run(stack, buyers.subList(0, n), category++, n == 500 ? 50 : n, file);
                    } catch (AssertionError failure) {
                        failures.add(file + ": " + failure.getMessage());
                    }
                }
            }
            assertThat(failures).isEmpty();
        }
    }
}
