package com.ticket.program.repository;

import com.ticket.program.entity.Seat;

import java.util.List;

/**
 * 数据库座位仓储，负责座位锁定、确认和释放。
 */
public interface SeatRepository {

    List<Seat> findByProgramAndCategory(Long programId, Long categoryId);

    List<Seat> findSpecific(Long programId, Long categoryId, Long showTimeId, List<String> seatNos);

    long countByProgramAndCategory(Long programId, Long categoryId);

    void batchInsert(List<Seat> seats);

    /** 未售 → 锁定：CAS 保证不会重复锁定，返回实际锁定行数 */
    int lockSeats(Long categoryId, Long showTimeId, List<String> seatNos, String orderNumber);

    /** 锁定 → 已售：只更新该订单名下的座位 */
    int confirmSeats(String orderNumber);

    /** 锁定/已售 → 未售：只释放该订单名下的座位 */
    int releaseSeats(String orderNumber);

    /** 改签占座：把指定场次/票档的未售座位直接售出并归到订单名下，返回实际售出数 */
    int sellSeats(Long categoryId, Long showTimeId, List<String> seatNos, String orderNumber);

    /** 按票释放：只释放该订单在指定场次/票档下的指定座位，返回实际释放数 */
    int releaseSpecificSeats(Long categoryId, Long showTimeId, List<String> seatNos, String orderNumber);
}
