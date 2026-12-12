package com.ticket.program.infrastructure.cache;

import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.infrastructure.config.ProgramProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 节目 ID 布隆过滤器（Redis bitmap + Lua）。
 * <p>
 * 作用：缓存穿透防护。随机/伪造的节目 ID 在布隆过滤器里直接判定“一定不存在”，
 * 不再穿透到 MySQL；只有“可能存在”的请求才允许查缓存和数据库（误判率由配置决定）。
 * </p>
 * <p>
 * 设计取舍：
 * <ul>
 *     <li>用 Redis bitmap 而不是进程内 Guava BloomFilter —— 多实例共享同一份判定结果，新增节目后所有节点立即可见；</li>
 *     <li>写/查都用 Lua 一次提交多个位，避免 k 次网络往返；</li>
 *     <li>Redis 异常时一律 fail-open（视为可能存在），宁可多查一次库，也不能让读接口不可用。</li>
 * </ul>
 * 注意：布隆过滤器不支持删除，节目删除后仍可能被判“存在”，由空值缓存兜底，属预期行为。
 */
@Component
public class ProgramBloomFilter {

    private static final Logger log = LoggerFactory.getLogger(ProgramBloomFilter.class);

    /** 一次 Lua 最多提交的位下标数，避免单个命令参数过大 */
    private static final int MAX_OFFSETS_PER_CALL = 2048;

    /** 启动预热时每批写入的节目数 */
    private static final int WARM_UP_BATCH_SIZE = 200;

    private final StringRedisTemplate stringRedisTemplate;

    private final ProgramRepository programRepository;

    private final ProgramProperties properties;

    private final DefaultRedisScript<Long> bloomAddScript;

    private final DefaultRedisScript<Long> bloomCheckScript;

    private final long bitSize;

    private final int hashCount;

    private final String key;

    /**
     * 本实例预热是否完成。
     * <p>未完成时查询一律 fail-open：否则 Redis 里还是空 bitmap，会把所有节目都判成“不存在”，
     * 造成大面积 404；预热失败（如数据库暂时不可用）时同样放行，交给缓存/数据库兜底。</p>
     */
    private volatile boolean ready;

    public ProgramBloomFilter(StringRedisTemplate stringRedisTemplate,
                              ProgramRepository programRepository,
                              ProgramProperties properties,
                              @Qualifier("bloomAddScript") DefaultRedisScript<Long> bloomAddScript,
                              @Qualifier("bloomCheckScript") DefaultRedisScript<Long> bloomCheckScript) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.programRepository = programRepository;
        this.properties = properties;
        this.bloomAddScript = bloomAddScript;
        this.bloomCheckScript = bloomCheckScript;
        this.bitSize = BloomFilterHasher.optimalBits(
                properties.getBloom().getExpectedInsertions(), properties.getBloom().getFalsePositiveRate());
        this.hashCount = BloomFilterHasher.optimalHashCount(bitSize, properties.getBloom().getExpectedInsertions());
        this.key = properties.getBloom().getKey();
    }

    public boolean isEnabled() {
        return properties.getBloom().isEnabled();
    }

    /**
     * @return false 表示“一定不存在”；true 表示“可能存在”（含误判）
     */
    public boolean mightContain(Long programId) {
        if (!isEnabled() || programId == null || !ready) {
            return true;
        }
        try {
            List<String> args = toArgs(programId);
            Long hit = stringRedisTemplate.execute(bloomCheckScript, List.of(key), args.toArray());
            return hit == null || hit != 0L;
        } catch (RuntimeException e) {
            // 布隆过滤器不可用时 fail-open：多查一次库，但读接口不能因此报错
            log.warn("布隆过滤器查询失败，按可能存在处理 programId={}", programId, e);
            return true;
        }
    }

    /** 新增节目时写入布隆过滤器（失败只影响穿透率，不影响业务） */
    public void add(Long programId) {
        if (!isEnabled() || programId == null) {
            return;
        }
        try {
            List<String> args = toArgs(programId);
            stringRedisTemplate.execute(bloomAddScript, List.of(key), args.toArray());
        } catch (RuntimeException e) {
            log.warn("布隆过滤器写入失败 programId={}", programId, e);
        }
    }

    /**
     * 启动预热：把全库节目 ID 写入布隆过滤器。
     * <p>只写 ID 列表，不加载整行数据；写失败不影响启动，后续查询会 fail-open。</p>
     */
    @EventListener(ApplicationReadyEvent.class)
    public void warmUpOnStartup() {
        if (!isEnabled()) {
            log.info("节目布隆过滤器未启用，跳过预热");
            return;
        }
        try {
            long start = System.currentTimeMillis();
            List<Long> ids = programRepository.findAllIds();
            for (int from = 0; from < ids.size(); from += WARM_UP_BATCH_SIZE) {
                List<Long> batch = ids.subList(from, Math.min(from + WARM_UP_BATCH_SIZE, ids.size()));
                List<String> args = new ArrayList<>(batch.size() * hashCount);
                for (Long id : batch) {
                    args.addAll(toArgs(id));
                    if (args.size() >= MAX_OFFSETS_PER_CALL) {
                        stringRedisTemplate.execute(bloomAddScript, List.of(key), args.toArray());
                        args.clear();
                    }
                }
                if (!args.isEmpty()) {
                    stringRedisTemplate.execute(bloomAddScript, List.of(key), args.toArray());
                }
            }
            log.info("节目布隆过滤器预热完成，节目数={} 位数组={} 哈希个数={} 耗时={}ms",
                    ids.size(), bitSize, hashCount, System.currentTimeMillis() - start);
            ready = true;
        } catch (RuntimeException e) {
            log.warn("节目布隆过滤器预热失败，查询将退化为直查缓存/数据库", e);
        }
    }

    private List<String> toArgs(Long programId) {
        long[] offsets = BloomFilterHasher.offsets(programId, bitSize, hashCount);
        List<String> args = new ArrayList<>(offsets.length);
        for (long offset : offsets) {
            args.add(String.valueOf(offset));
        }
        return args;
    }

    /** 暴露给日志/运维接口的配置值 */
    public long bitSize() {
        return bitSize;
    }

    public int hashCount() {
        return hashCount;
    }

    public String key() {
        return key;
    }
}
