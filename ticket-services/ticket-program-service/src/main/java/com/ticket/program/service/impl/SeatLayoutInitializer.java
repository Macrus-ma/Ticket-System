package com.ticket.program.service.impl;

import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.entity.Program;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.TicketCategory;
import com.ticket.program.mapper.TicketCategoryMapper;
import com.ticket.program.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/** 按票档懒生成座位布局，与首次扣减使用同一个票档行锁。 */
@Component
@RequiredArgsConstructor
public class SeatLayoutInitializer {

    private static final Logger log = LoggerFactory.getLogger(SeatLayoutInitializer.class);

    /** 座位图固定每排座位数，末排可能不足 */
    private static final int SEATS_PER_ROW = 20;

    private final SeatRepository seatRepository;

    private final TicketCategoryMapper ticketCategoryMapper;

    @Transactional
    public List<Seat> ensure(Program program, TicketCategory category) {
        ticketCategoryMapper.lockById(category.id());
        return ensureLocked(program, category);
    }

    /** 调用方须已在当前事务内锁定该票档，避免重复执行 SELECT FOR UPDATE。 */
    List<Seat> ensureLocked(Program program, TicketCategory category) {
        List<Seat> existing = seatRepository.findByProgramAndCategory(program.id(), category.id());
        if (!existing.isEmpty()) {
            return existing;
        }
        List<Seat> generated = generate(program, category);
        seatRepository.batchInsert(generated);
        return generated;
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
                        null,
                        category.showTimeId()));
                generated++;
            }
        }
        log.info("生成座位布局 programId={} categoryId={} total={} rows={}",
                program.id(), category.id(), total, rows);
        return seats;
    }
}
