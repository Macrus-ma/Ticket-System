package com.ticket.program.application;

import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.redis.lock.DistributedLock;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.SeatRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 座位布局懒初始化器。
 * <p>
 * 首次访问/下单时按票档总库存生成固定布局。多实例同时首次访问会重复生成并撞唯一索引，
 * 虽然唯一索引能兜住数据，但会产生一次无谓的写入失败；这里用「本地锁 + Redis 分布式锁」
 * 把同一节目+票档的首次生成收敛为一次，后到的请求直接读已落库布局。
 * </p>
 */
@Component
public class SeatLayoutInitializer {

    private static final Logger log = LoggerFactory.getLogger(SeatLayoutInitializer.class);

    /** 座位图固定每排座位数，末排可能不足 */
    private static final int SEATS_PER_ROW = 20;

    private final SeatRepository seatRepository;

    public SeatLayoutInitializer(SeatRepository seatRepository) {
        this.seatRepository = seatRepository;
    }

    @DistributedLock(key = "'seat:layout:' + #program.id() + ':' + #category.id()",
            leaseMillis = 10_000, waitMillis = 3_000)
    public List<Seat> ensure(Program program, TicketCategory category) {
        List<Seat> existing = seatRepository.findByProgramAndCategory(program.id(), category.id());
        if (!existing.isEmpty()) {
            return existing;
        }
        List<Seat> generated = generate(program, category);
        try {
            seatRepository.batchInsert(generated);
            return generated;
        } catch (DuplicateKeyException e) {
            // 锁失效或跨版本并发时仍可能撞唯一索引，以已落库的数据为准
            log.info("座位布局已被其他实例生成，改读已落库数据 programId={} categoryId={}",
                    program.id(), category.id());
            return seatRepository.findByProgramAndCategory(program.id(), category.id());
        }
    }

    private List<Seat> generate(Program program, TicketCategory category) {
        int total = category.totalStock() == null ? 0 : category.totalStock();
        int rows = (total + SEATS_PER_ROW - 1) / SEATS_PER_ROW;
        List<Seat> seats = new ArrayList<>(total);
        int generated = 0;
        for (int row = 1; row <= rows && generated < total; row++) {
            int cols = Math.min(SEATS_PER_ROW, total - generated);
            for (int col = 1; col <= cols; col++) {
                String seatNo = String.format("%d-%03d-%03d", category.id(), row, col);
                seats.add(new Seat(
                        SnowflakeIdGenerator.getInstance().nextId(),
                        program.id(),
                        category.id(),
                        seatNo,
                        row,
                        col,
                        category.name(),
                        category.price(),
                        Seat.UNSOLD,
                        null));
                generated++;
            }
        }
        log.info("生成座位布局 programId={} categoryId={} total={} rows={}",
                program.id(), category.id(), total, rows);
        return seats;
    }
}
