package com.ticket.program.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.program.converter.SeatConverter;
import com.ticket.program.entity.Seat;
import com.ticket.program.entity.po.SeatPO;
import com.ticket.program.mapper.SeatMapper;
import com.ticket.program.repository.SeatRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.List;

/**
 * 座位仓储实现。批量插入按 500 条分片，避免单条 SQL 过长。
 */
@Repository
@RequiredArgsConstructor
public class SeatRepositoryImpl implements SeatRepository {

    private static final int BATCH_SIZE = 500;

    private final SeatMapper seatMapper;
    private final SeatConverter seatConverter;

    @Override
    public List<Seat> findByProgramAndCategory(Long programId, Long categoryId) {
        LambdaQueryWrapper<SeatPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(SeatPO::getProgramId, programId).
                eq(SeatPO::getCategoryId, categoryId).
                orderByAsc(SeatPO::getRowNo).
                orderByAsc(SeatPO::getColNo);
        return seatMapper.selectList(wrapper).stream().map(seatConverter::toDomain).toList();
    }

    @Override
    public List<Seat> findSpecific(Long programId, Long categoryId, Long showTimeId, List<String> seatNos) {
        var query = Wrappers.lambdaQuery(SeatPO.class).
                eq(SeatPO::getProgramId, programId).
                eq(SeatPO::getCategoryId, categoryId).
                eq(SeatPO::getShowTimeId, showTimeId).
                in(SeatPO::getSeatNo, seatNos);
        return seatMapper.selectList(query).stream().map(seatConverter::toDomain).toList();
    }

    @Override
    public long countByProgramAndCategory(Long programId, Long categoryId) {
        LambdaQueryWrapper<SeatPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(SeatPO::getProgramId, programId).
                eq(SeatPO::getCategoryId, categoryId);
        return seatMapper.selectCount(wrapper);
    }

    @Override
    public void batchInsert(List<Seat> seats) {
        if (seats == null || seats.isEmpty()) {
            return;
        }
        List<SeatPO> chunk = new ArrayList<>(BATCH_SIZE);
        for (Seat seat : seats) {
            chunk.add(seatConverter.toPO(seat));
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
    public int lockSeats(Long categoryId, Long showTimeId, List<String> seatNos, String orderNumber) {
        if (seatNos == null || seatNos.isEmpty()) {
            return 0;
        }
        return seatMapper.lockSeats(categoryId, showTimeId, seatNos, orderNumber);
    }

    @Override
    public int confirmSeats(String orderNumber) {
        return seatMapper.confirmSeats(orderNumber);
    }

    @Override
    public int releaseSeats(String orderNumber) {
        return seatMapper.releaseSeats(orderNumber);
    }

    @Override
    public int sellSeats(Long categoryId, Long showTimeId, List<String> seatNos, String orderNumber) {
        if (seatNos == null || seatNos.isEmpty()) {
            return 0;
        }
        return seatMapper.sellSeats(categoryId, showTimeId, seatNos, orderNumber);
    }

    @Override
    public int releaseSpecificSeats(Long categoryId, Long showTimeId, List<String> seatNos,
                                    String orderNumber) {
        if (seatNos == null || seatNos.isEmpty()) {
            return 0;
        }
        return seatMapper.releaseSpecificSeats(categoryId, showTimeId, seatNos, orderNumber);
    }
}
