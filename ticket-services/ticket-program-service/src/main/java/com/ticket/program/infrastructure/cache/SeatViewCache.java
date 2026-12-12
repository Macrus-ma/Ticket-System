package com.ticket.program.infrastructure.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.api.program.dto.SeatDTO;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class SeatViewCache {

    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
            local current = redis.call('HGET', KEYS[1], 'revision')
            if current and tonumber(current) >= tonumber(ARGV[1]) then return 0 end
            redis.call('HSET', KEYS[1], 'revision', ARGV[1], 'seats', ARGV[2])
            redis.call('EXPIRE', KEYS[1], 30)
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;

    public SeatViewCache(StringRedisTemplate redis, ObjectMapper json) {
        this.redis = redis;
        this.json = json;
    }

    /** 读取座位视图缓存；Hash 里没有 seats 字段（未发布过）时返回空 Optional，由调用方回源数据库 */
    public Optional<List<SeatDTO>> read(Long showTimeId, Long categoryId) throws JsonProcessingException {
        Object seats = redis.opsForHash().get(key(showTimeId, categoryId), "seats");
        return seats == null ? Optional.empty()
                : Optional.of(json.readValue(seats.toString(), new TypeReference<>() {}));
    }

    public void publish(Long showTimeId, Long categoryId, long revision, List<SeatDTO> seats)
            throws JsonProcessingException {
        redis.execute(PUBLISH, List.of(key(showTimeId, categoryId)), Long.toString(revision),
                json.writeValueAsString(seats));
    }

    private String key(Long showTimeId, Long categoryId) {
        return "ticket:seat:view:" + showTimeId + ":" + categoryId;
    }
}
