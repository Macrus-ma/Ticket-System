package com.ticket.program.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface StockReservationMapper {

    /** 扣减、取消与确认都持有同一个订单库存行锁，直到事务提交。 */
    @Insert("""
            INSERT INTO d_stock_reservation (order_number, released) VALUES (#{orderNumber}, 0)
            ON DUPLICATE KEY UPDATE order_number = #{orderNumber}
            """)
    void lock(String orderNumber);

    @Select("SELECT released FROM d_stock_reservation WHERE order_number = #{orderNumber}")
    boolean isReleased(String orderNumber);

    @Update("UPDATE d_stock_reservation SET released = 1 WHERE order_number = #{orderNumber}")
    void markReleased(String orderNumber);
}
