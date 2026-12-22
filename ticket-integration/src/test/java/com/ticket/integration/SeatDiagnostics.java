package com.ticket.integration;

import com.fasterxml.jackson.databind.JsonNode;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SeatDiagnostics {

    static void resetStatistics(TicketStack stack) throws SQLException {
        // 仅在 Testcontainers 独占的 MySQL 实例上划分统计窗口，不采集原始 SQL。
        CommerceIT.update(stack, "UPDATE performance_schema.setup_consumers SET ENABLED='YES' " +
                "WHERE NAME='events_statements_history_long'");
        CommerceIT.update(stack, "TRUNCATE TABLE performance_schema.events_statements_history_long");
        CommerceIT.update(stack, "TRUNCATE TABLE performance_schema.events_statements_summary_by_digest");
    }

    static List<Map<String, Object>> statements(TicketStack stack) throws SQLException {
        String sql = """
                SELECT SCHEMA_NAME, DIGEST_TEXT, COUNT_STAR, SUM_TIMER_WAIT/1e9, MAX_TIMER_WAIT/1e9,
                       SUM_LOCK_TIME/1e9, SUM_ROWS_EXAMINED, SUM_ROWS_AFFECTED, SUM_ERRORS
                FROM performance_schema.events_statements_summary_by_digest
                WHERE SCHEMA_NAME LIKE 'ticket%' AND DIGEST_TEXT IS NOT NULL
                  AND DIGEST_TEXT NOT LIKE '%performance_schema%'
                ORDER BY SUM_TIMER_WAIT DESC
                """;
        var results = new ArrayList<Map<String, Object>>();
        try (var db = stack.database(); var stmt = db.createStatement(); var rows = stmt.executeQuery(sql)) {
            while (rows.next()) {
                results.add(Map.of("schema", rows.getString(1), "digest", rows.getString(2),
                        "count", rows.getLong(3), "totalMs", rows.getDouble(4), "maxMs", rows.getDouble(5),
                        "lockMs", rows.getDouble(6), "examined", rows.getLong(7),
                        "affected", rows.getLong(8), "errors", rows.getLong(9)));
            }
        }
        return results;
    }

    // MySQL 二进制预编译执行可能没有 digest。只导出按操作和表分类的汇总，不导出原文。
    static List<Map<String, Object>> orderSql(TicketStack stack) throws SQLException {
        String sql = """
                SELECT CURRENT_SCHEMA, EVENT_NAME,
                       REGEXP_SUBSTR(LOWER(SQL_TEXT), 'd_order(_request)?_[0-3]') AS physical_table,
                       COUNT(*), SUM(TIMER_WAIT)/1e9, MAX(TIMER_WAIT)/1e9, SUM(TIMER_WAIT >= 100e9),
                       SUM(ROWS_EXAMINED)
                FROM performance_schema.events_statements_history_long
                WHERE CURRENT_SCHEMA IN ('ticket_order_0','ticket_order_1')
                GROUP BY CURRENT_SCHEMA, EVENT_NAME, physical_table
                ORDER BY SUM(TIMER_WAIT) DESC
                """;
        var results = new ArrayList<Map<String, Object>>();
        try (var db = stack.database(); var stmt = db.createStatement(); var rows = stmt.executeQuery(sql)) {
            while (rows.next()) {
                results.add(Map.of("schema", rows.getString(1), "event", rows.getString(2),
                        "table", java.util.Objects.toString(rows.getString(3), "other"),
                        "count", rows.getLong(4), "totalMs", rows.getDouble(5), "maxMs", rows.getDouble(6),
                        "over100ms", rows.getLong(7), "examined", rows.getLong(8)));
            }
        }
        return results;
    }

    // 服务端锁定读结束至同一连接下一次提交/回滚结束。排除取锁等待，包含提交耗时。
    static List<Double> categoryLockWindows(TicketStack stack) throws SQLException {
        String sql = """
                WITH events AS (
                    SELECT DIGEST_TEXT, TIMER_END,
                           MIN(CASE WHEN EVENT_NAME IN ('statement/sql/commit','statement/sql/rollback')
                                    THEN TIMER_END END)
                               OVER (PARTITION BY THREAD_ID ORDER BY EVENT_ID
                                     ROWS BETWEEN CURRENT ROW AND UNBOUNDED FOLLOWING) AS tx_end
                    FROM performance_schema.events_statements_history_long
                    WHERE CURRENT_SCHEMA = 'ticket_program'
                )
                SELECT (tx_end - TIMER_END)/1e9 AS elapsed_ms
                FROM events
                WHERE DIGEST_TEXT LIKE 'SELECT * FROM `d_ticket_category` %FOR UPDATE%'
                ORDER BY elapsed_ms
                """;
        var windows = new ArrayList<Double>();
        try (var db = stack.database(); var stmt = db.createStatement(); var rows = stmt.executeQuery(sql)) {
            while (rows.next()) {
                windows.add(rows.getObject(1, Double.class));
            }
        }
        return windows;
    }

    static List<Integer> physicalCounts(TicketStack stack, int category, boolean requests) throws SQLException {
        var counts = new ArrayList<Integer>();
        try (var db = stack.database(); var stmt = db.createStatement()) {
            for (int bucket = 0; bucket < 8; bucket++) {
                String prefix = "ticket_order_" + bucket / 4 + ".d_order_";
                String sql = requests
                        ? "SELECT COUNT(*) FROM " + prefix + "request_" + bucket % 4
                        + " WHERE JSON_UNQUOTE(JSON_EXTRACT(command_json,'$.categoryId'))='" + category + "'"
                        : "SELECT COUNT(*) FROM " + prefix + bucket % 4 + " o JOIN " + prefix + "item_" + bucket % 4
                        + " i ON o.order_number=i.order_number WHERE i.category_id=" + category;
                try (var rows = stmt.executeQuery(sql)) {
                    rows.next();
                    counts.add(rows.getInt(1));
                }
            }
        }
        return counts;
    }

    static void export(TicketStack stack, Path file, List<SeatRace.Outcome> results) throws Exception {
        // 等待各服务批量导出，查询开销不计入客户端延迟。只保留白名单字段。
        Thread.sleep(8000);
        var traces = new ArrayList<Map<String, Object>>();
        for (var result : results) {
            String id = result.traceId();
            if (!id.matches("[0-9a-f]{32}")) {
                continue;
            }
            var trace = stack.trace(id);
            var spans = new ArrayList<Map<String, Object>>();
            for (var span : trace.path("spans")) {
                spans.add(summary(trace, span));
            }
            traces.add(Map.of("id", id, "status", result.status(), "initial", result.initial(),
                    "ms", result.ms(), "success", result.number() != null, "spans", spans));
        }
        stack.json.writeValue(file.resolveSibling(file.getFileName() + ".traces.json").toFile(), traces);
    }

    private static Map<String, Object> summary(JsonNode trace, JsonNode span) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("service", trace.path("processes").path(span.path("processID").asText()).path("serviceName").asText());
        fields.put("name", span.path("operationName").asText());
        fields.put("id", span.path("spanID").asText());
        fields.put("parent", span.at("/references/0/spanID").asText());
        fields.put("start", span.path("startTime").asLong());
        fields.put("us", span.path("duration").asLong());
        for (var tag : span.path("tags")) {
            String name = tag.path("key").asText();
            if (Set.of("mapper", "pool", "error.type").contains(name)) {
                fields.put(name, tag.path("value").asText());
            }
        }
        return fields;
    }
}
