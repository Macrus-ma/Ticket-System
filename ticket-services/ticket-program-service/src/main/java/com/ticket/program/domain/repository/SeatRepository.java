package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.Seat;

import java.util.List;

/**
 * 数据库座位仓储，负责座位锁定、确认和释放。
 */
public interface SeatRepository {

    List<Seat> findByProgramAndCategory(Long programId, Long categoryId);

    long countByProgramAndCategory(Long programId, Long categoryId);

    void batchInsert(List<Seat> seats);

    /** 未售 → 锁定：CAS 保证不会重复锁定，返回实际锁定行数 */
    int lockSeats(Long categoryId, List<String> seatNos, String orderNumber);

    /** 锁定 → 已售：只更新该订单名下的座位 */
    int confirmSeats(String orderNumber);

    /** 锁定/已售 → 未售：只释放该订单名下的座位 */
    int releaseSeats(String orderNumber);
}
