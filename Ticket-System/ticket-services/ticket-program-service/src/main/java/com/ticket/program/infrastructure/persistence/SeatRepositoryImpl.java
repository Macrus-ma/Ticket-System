package com.ticket.program.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.repository.SeatRepository;
import com.ticket.program.infrastructure.persistence.mapper.SeatMapper;
import com.ticket.program.infrastructure.persistence.po.SeatPO;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;

/**
 * 座位仓储实现。批量插入按 500 条分片，避免单条 SQL 过长。
 */
@Repository
public class SeatRepositoryImpl implements SeatRepository {

    private static final int BATCH_SIZE = 500;

    private final SeatMapper seatMapper;

    public SeatRepositoryImpl(SeatMapper seatMapper) {
        this.seatMapper = seatMapper;
    }

    @Override
    public List<Seat> findByProgramAndCategory(Long programId, Long categoryId) {
        LambdaQueryWrapper<SeatPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(SeatPO::getProgramId, programId)
                .eq(SeatPO::getCategoryId, categoryId)
                .orderByAsc(SeatPO::getRowNo)
                .orderByAsc(SeatPO::getColNo);
        return seatMapper.selectList(wrapper).stream().map(this::toDomain).toList();
    }

    @Override
    public long countByProgramAndCategory(Long programId, Long categoryId) {
        LambdaQueryWrapper<SeatPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(SeatPO::getProgramId, programId)
                .eq(SeatPO::getCategoryId, categoryId);
        return seatMapper.selectCount(wrapper);
    }

    @Override
    public void batchInsert(List<Seat> seats) {
        if (seats == null || seats.isEmpty()) {
            return;
        }
        List<SeatPO> chunk = new ArrayList<>(BATCH_SIZE);
        for (Seat seat : seats) {
            chunk.add(toPO(seat));
            if (chunk.size() >= BATCH_SIZE) {
                seatMapper.insertBatch(chunk);
                chunk = new ArrayList<>(BATCH_SIZE);
            }
        }
        if (!chunk.isEmpty()) {
            seatMapper.insertBatch(chunk);
        }
    }

    @Override
    public int lockSeats(Long categoryId, List<String> seatNos, String orderNumber) {
        if (seatNos == null || seatNos.isEmpty()) {
            return 0;
        }
        return seatMapper.lockSeats(categoryId, seatNos, orderNumber);
    }

    @Override
    public int confirmSeats(String orderNumber) {
        return seatMapper.confirmSeats(orderNumber);
    }

    @Override
    public int releaseSeats(String orderNumber) {
        return seatMapper.releaseSeats(orderNumber);
    }

    private Seat toDomain(SeatPO po) {
        return new Seat(po.getId(), po.getProgramId(), po.getCategoryId(), po.getSeatNo(),
                po.getRowNo(), po.getColNo(), po.getArea(), po.getPrice(),
                po.getSellStatus() == null ? Seat.UNSOLD : po.getSellStatus(), po.getOrderNumber(), po.getShowTimeId());
    }

    private SeatPO toPO(Seat seat) {
        SeatPO po = new SeatPO();
        po.setId(seat.id());
        po.setProgramId(seat.programId());
        po.setCategoryId(seat.categoryId());
        po.setShowTimeId(seat.showTimeId());
        po.setSeatNo(seat.seatNo());
        po.setRowNo(seat.rowNo());
        po.setColNo(seat.colNo());
        po.setArea(seat.area());
        po.setPrice(seat.price());
        po.setSellStatus(Seat.UNSOLD);
        po.setVersion(0);
        return po;
    }
}
