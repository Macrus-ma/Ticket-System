package com.ticket.program.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.ticket.api.program.dto.SeatDTO;
import com.ticket.api.program.dto.SeatMapDTO;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.program.application.SeatLayoutInitializer;
import com.ticket.program.application.ShowTimeResolver;
import com.ticket.program.domain.model.Program;
import com.ticket.program.domain.model.ProgramShowTime;
import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.model.TicketCategory;
import com.ticket.program.domain.repository.ProgramRepository;
import com.ticket.program.domain.repository.SeatRepository;
import com.ticket.program.domain.repository.TicketCategoryRepository;
import com.ticket.program.infrastructure.cache.SeatViewCache;
import com.ticket.program.infrastructure.persistence.mapper.StockCacheTaskMapper;
import com.ticket.program.application.SeatService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

@Service
public class SeatServiceImpl implements SeatService {

    private static final Logger log = LoggerFactory.getLogger(SeatServiceImpl.class);
    private static final int SEATS_PER_ROW = 20;

    private final ProgramRepository programs;
    private final TicketCategoryRepository categories;
    private final SeatRepository seats;
    private final SeatLayoutInitializer layout;
    private final ShowTimeResolver showTimes;
    private final SeatViewCache cache;
    private final StockCacheTaskMapper cacheTasks;

    public SeatServiceImpl(ProgramRepository programs, TicketCategoryRepository categories,
                                  SeatRepository seats, SeatLayoutInitializer layout, ShowTimeResolver showTimes,
                                  SeatViewCache cache, StockCacheTaskMapper cacheTasks) {
        this.programs = programs;
        this.categories = categories;
        this.seats = seats;
        this.layout = layout;
        this.showTimes = showTimes;
        this.cache = cache;
        this.cacheTasks = cacheTasks;
    }

    @Override
    public SeatMapDTO getSeatMap(Long programId, Long categoryId, Long showTimeId) {
        Program program = programs.findById(programId).
                orElseThrow(() -> new BusinessException(ResultCode.PROGRAM_NOT_FOUND));
        ProgramShowTime show = showTimes.resolve(programId, showTimeId);
        TicketCategory category = categories.findById(categoryId).
                filter(item -> Objects.equals(item.programId(), programId) && Objects.equals(item.showTimeId(), show.id())).
                orElseThrow(() -> new BusinessException(ResultCode.PARAM_ERROR, "票档不属于该场次"));
        List<SeatDTO> view = readSeats(show.id(), categoryId).
                orElseGet(() -> {
                    List<Seat> current = seats.findByProgramAndCategory(programId, categoryId);
                    if (current.isEmpty()) {
                        current = layout.ensure(program, category);
                    }
                    return current.stream().map(this::toDTO).toList();
                });
        int rows = view.stream().mapToInt(SeatDTO::rowNo).max().orElse(0);
        return new SeatMapDTO(programId, categoryId, category.name(), category.price(), rows,
                SEATS_PER_ROW, view.size(), category.remainStock(), view);
    }

    @Scheduled(fixedDelayString = "${ticket.program.seat-cache-refresh-ms:1000}")
    public void refreshSeatViews() {
        for (StockCacheTaskMapper.Task task : cacheTasks.findDue()) {
            try {
                TicketCategory category = categories.findById(task.categoryId()).orElseThrow();
                List<SeatDTO> view = seats.findByProgramAndCategory(category.programId(), category.id()).stream().
                        map(this::toDTO).toList();
                if (!view.isEmpty()) {
                    cache.publish(task.showTimeId(), category.id(), task.revision(), view);
                }
                cacheTasks.acknowledge(task.categoryId(), task.revision());
            } catch (RuntimeException | JsonProcessingException e) {
                log.warn("座位缓存刷新等待重试 categoryId={}", task.categoryId(), e);
            }
        }
    }

    /** 读座位视图缓存；缓存不可用/未发布时返回空 Optional，调用方回源数据库 */
    private Optional<List<SeatDTO>> readSeats(Long showTimeId, Long categoryId) {
        try {
            return cache.read(showTimeId, categoryId);
        } catch (RuntimeException | JsonProcessingException e) {
            log.debug("座位缓存不可用，读取数据库 categoryId={}", categoryId, e);
            return Optional.empty();
        }
    }

    private SeatDTO toDTO(Seat seat) {
        return new SeatDTO(seat.id(), seat.seatNo(), seat.rowNo(), seat.colNo(), seat.area(), seat.price(), seat.status());
    }
}
