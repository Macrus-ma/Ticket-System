package com.ticket.integration;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

final class SeatProbe implements AutoCloseable {
    private final TicketStack stack;
    private final Map<String, Object> report;
    private final List<String> pools = new ArrayList<>();
    private final ScheduledExecutorService sampler = Executors.newSingleThreadScheduledExecutor();
    private final Map<String, Double> peaks = new TreeMap<>();
    private final Map<String, Double> before;
    private final long start;

    SeatProbe(TicketStack stack, Map<String, Object> report) throws Exception {
        this.stack = stack;
        this.report = report;
        for (var tag : metric("hikaricp.connections.active").path("availableTags")) {
            if ("pool".equals(tag.path("tag").asText())) {
                tag.path("values").forEach(v -> pools.add(v.asText()));
            }
        }
        if (pools.isEmpty()) {
            throw new IllegalStateException("Missing Hikari metrics");
        }
        for (String pool : pools) {
            var max = metric("hikaricp.connections.max?tag=pool:" + pool);
            report.put(pool + ".max", max.at("/measurements/0/value").asInt(-1));
        }
        before = snapshot();
        start = System.nanoTime();
        sampler.scheduleWithFixedDelay(this::sample, 0, 250, TimeUnit.MILLISECONDS);
    }

    private JsonNode metric(String name) throws Exception {
        var response = stack.get("trade", "/actuator/metrics/" + name, null);
        if (response.status() == 404) {
            return stack.json.createObjectNode();
        }
        if (response.status() != 200) {
            throw new IllegalStateException(name + " HTTP " + response.status());
        }
        return response.json();
    }

    private void sample() {
        try {
            for (String pool : pools) {
                for (String field : List.of("pending", "active", "idle")) {
                    var data = metric("hikaricp.connections." + field + "?tag=pool:" + pool);
                    peaks.merge(pool + "." + field, data.at("/measurements/0/value").asDouble(-1), Math::max);
                }
            }
            peaks.merge("mysqlConnections", Double.parseDouble(CommerceIT.scalar(stack,
                    "SELECT VARIABLE_VALUE FROM performance_schema.global_status WHERE VARIABLE_NAME='Threads_connected'")), Math::max);
        } catch (Exception e) {
            peaks.merge("failedSamples", 1.0, Double::sum);
        }
    }

    private Map<String, Double> snapshot() throws Exception {
        var counters = new TreeMap<String, Double>();
        var names = new LinkedHashMap<String, String>();
        for (String stage : List.of("history", "register", "loadTicketUsers", "buyer.rows", "precheck", "claim",
                "ticketAdmit", "reserve", "save")) {
            names.put(stage, "ticket.order.create." + stage);
        }
        names.put("busy", "ticket.order.seat.precheck?tag=result:busy");
        for (String pool : pools) {
            for (String field : List.of("acquire", "usage", "timeout")) {
                names.put(pool + "." + field, "hikaricp.connections." + field + "?tag=pool:" + pool);
            }
        }
        for (var entry : names.entrySet()) {
            for (var value : metric(entry.getValue()).path("measurements")) {
                String stat = value.path("statistic").asText();
                if ("COUNT".equals(stat) || "TOTAL_TIME".equals(stat)) {
                    counters.put(entry.getKey() + "." + stat, value.path("value").asDouble());
                }
            }
        }
        for (String field : List.of("COUNT_INSERT", "COUNT_UPDATE")) {
            counters.put(field, Double.parseDouble(CommerceIT.scalar(stack, "SELECT SUM(" + field +
                    ") FROM performance_schema.table_io_waits_summary_by_table WHERE OBJECT_NAME LIKE 'd_order_request_%'")));
        }
        for (int db = 0; db < 2; db++) {
            counters.put("ds_" + db + ".inserts", Double.parseDouble(CommerceIT.scalar(stack,
                    "SELECT COALESCE(SUM(COUNT_INSERT),0) FROM performance_schema.table_io_waits_summary_by_table " +
                            "WHERE OBJECT_SCHEMA='ticket_order_" + db + "' AND OBJECT_NAME LIKE 'd_order_request_%'")));
        }
        for (String field : List.of("Innodb_row_lock_waits", "Innodb_row_lock_time")) {
            counters.put(field, Double.parseDouble(CommerceIT.scalar(stack,
                    "SELECT VARIABLE_VALUE FROM performance_schema.global_status WHERE VARIABLE_NAME='" + field + "'")));
        }
        var cpu = stack.mysql.execInContainer("cat", "/sys/fs/cgroup/cpu.stat");
        cpu.getStdout().lines().filter(line -> line.startsWith("usage_usec ")).
                forEach(line -> counters.put("mysqlCpuUs", Double.parseDouble(line.split(" ")[1])));
        return counters;
    }

    @Override
    public void close() throws Exception {
        sampler.shutdown();
        if (!sampler.awaitTermination(30, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Sampling timeout");
        }
        var after = snapshot();
        after.replaceAll((k, v) -> v - before.getOrDefault(k, 0.0));
        report.put("seconds", (System.nanoTime() - start) / 1e9);
        report.put("delta", after);
        report.put("peak", peaks);
    }
}
