package com.ticket.program.application;

import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.SeatRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.ticket.program.infrastructure.persistence.mapper.TicketCategoryMapper;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 按票档懒生成座位布局，与首次扣减使用同一个票档行锁。 */
@Component
public class SeatLayoutInitializer {

    private static final Logger log = LoggerFactory.getLogger(SeatLayoutInitializer.class);

    /** 座位图固定每排座位数，末排可能不足 */
    private static final int SEATS_PER_ROW = 20;

    private final SeatRepository seatRepository;

    private final TicketCategoryMapper categories;

    public SeatLayoutInitializer(SeatRepository seatRepository, TicketCategoryMapper categories) {
        this.seatRepository = seatRepository;
        this.categories = categories;
    }

    @Transactional
    public List<Seat> ensure(Program program, TicketCategory category) {
        categories.lockById(category.id());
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
