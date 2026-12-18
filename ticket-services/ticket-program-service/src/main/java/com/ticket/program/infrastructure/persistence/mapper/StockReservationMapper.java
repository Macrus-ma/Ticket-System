package com.ticket.program.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Param;

import java.util.List;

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

    /** 批量锁定多个订单的库存行，按调用方传入的排序顺序避免批量事务之间的死锁。 */
    @Insert("""
            <script>
            INSERT INTO d_stock_reservation (order_number, released) VALUES
            <foreach collection="orderNumbers" item="number" separator=",">(#{number}, 0)</foreach>
            ON DUPLICATE KEY UPDATE order_number = order_number
            </script>
            """)
    void lockBatch(@Param("orderNumbers") List<String> orderNumbers);

    @Select("SELECT released FROM d_stock_reservation WHERE order_number = #{orderNumber}")
    boolean isReleased(String orderNumber);

    @Select("""
            <script>
            SELECT order_number FROM d_stock_reservation
            WHERE released = 1 AND order_number IN
            <foreach collection="orderNumbers" item="number" open="(" separator="," close=")">#{number}</foreach>
            </script>
            """)
    List<String> findReleased(@Param("orderNumbers") List<String> orderNumbers);

    @Update("UPDATE d_stock_reservation SET released = 1 WHERE order_number = #{orderNumber}")
    void markReleased(String orderNumber);
}
