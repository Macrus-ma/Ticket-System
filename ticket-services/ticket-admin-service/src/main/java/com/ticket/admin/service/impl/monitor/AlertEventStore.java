package com.ticket.admin.service.impl.monitor;

import com.ticket.admin.config.monitor.AdminProperties;
import com.ticket.admin.dto.monitor.AlertEvent;
import com.ticket.admin.rule.monitor.AlertStateMachine;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** 所有监控实例共用状态机快照、告警历史和待推送队列。 */
@Repository
@RequiredArgsConstructor
public class AlertEventStore {

    private static final Logger log = LoggerFactory.getLogger(AlertEventStore.class);

    public static final int MAX_RETAINED_EVENTS = 200;
    private static final int PENDING_LIMIT = 2000;
    private static final int DELIVERY_BATCH = 20;
    private static final String STATE = "ticket:monitor:{alerts}:state";
    private static final String RECENT = "ticket:monitor:{alerts}:recent";
    private static final String PENDING = "ticket:monitor:{alerts}:pending";
    private static final RedisScript<Long> RECORD = RedisScript.of("""
            if (redis.call('GET', KEYS[1]) or '') ~= ARGV[1] then
                return 0
            end
            redis.call('SET', KEYS[1], ARGV[2])
            for i = 5, #ARGV do
                redis.call('LPUSH', KEYS[2], ARGV[i])
                redis.call('RPUSH', KEYS[3], ARGV[i])
            end
            redis.call('LTRIM', KEYS[2], 0, tonumber(ARGV[3]) - 1)
            local overflow = math.max(0, redis.call('LLEN', KEYS[3]) - tonumber(ARGV[4]))
            redis.call('LTRIM', KEYS[3], -tonumber(ARGV[4]), -1)
            return overflow + 1
            """, Long.class);
    private static final RedisScript<Long> ACKNOWLEDGE = RedisScript.of("""
            for i = 1, #ARGV do
                redis.call('LREM', KEYS[1], 1, ARGV[i])
            end
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;
    private final AdminProperties properties;

    public void observe(List<AlertStateMachine.InstanceSnapshot> snapshots, long timestamp) {
        for (int attempt = 0; attempt < 5; attempt++) {
            String raw = redis.opsForValue().get(STATE);
            Snapshot previous = raw == null ? new Snapshot(0, AlertStateMachine.State.empty()) : jsonMapper.readValue(raw, Snapshot.class);
            if (previous.observedAt() >= timestamp) {
                return;
            }
            var machine = new AlertStateMachine(properties.getAlertAbsenceTolerance(), previous.state());
            List<AlertEvent> events = machine.evaluate(snapshots, timestamp);
            var args = new ArrayList<String>();
            args.add(raw == null ? "" : raw);
            args.add(jsonMapper.writeValueAsString(new Snapshot(timestamp, machine.state())));
            args.add(Integer.toString(MAX_RETAINED_EVENTS));
            args.add(Integer.toString(PENDING_LIMIT));
            for (AlertEvent event : events) {
                args.add(jsonMapper.writeValueAsString(new StoredEvent(UUID.randomUUID().toString(), event)));
            }
            Long written = redis.execute(RECORD, List.of(STATE, RECENT, PENDING), args.toArray(String[]::new));
            if (written == null || written == 0) {
                continue;
            }
            if (written > 1) {
                log.error("监控待推送队列达到上限，丢弃 {} 条最旧事件", written - 1);
            }
            for (AlertEvent event : events) {
                if (event.type() == AlertEvent.Type.DOWN) {
                    log.warn(event.message());
                } else {
                    log.info(event.message());
                }
            }
            return;
        }
        log.warn("监控告警状态写入竞争，等待下一次巡检");
    }

    public List<String> pending() {
        return redis.opsForList().range(PENDING, 0, DELIVERY_BATCH - 1);
    }

    public void acknowledge(List<String> batch) {
        redis.execute(ACKNOWLEDGE, List.of(PENDING), batch.toArray(String[]::new));
    }

    public List<AlertEvent> events(List<String> encoded) {
        return encoded.stream().
                map(value -> jsonMapper.readValue(value, StoredEvent.class).event()).
                toList();
    }

    public List<AlertEvent> recent(int limit) {
        int max = Math.max(1, Math.min(limit, MAX_RETAINED_EVENTS));
        return events(redis.opsForList().range(RECENT, 0, max - 1));
    }

    public record Snapshot(long observedAt, AlertStateMachine.State state) {
    }

    public record StoredEvent(String id, AlertEvent event) {
    }
}
