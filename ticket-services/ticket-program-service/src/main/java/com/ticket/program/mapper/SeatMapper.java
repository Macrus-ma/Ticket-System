package com.ticket.program.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.entity.po.SeatPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/**
 * 座位 Mapper。状态迁移全部使用带条件的 UPDATE，影响行数即 CAS 结果。
 */
@Mapper
public interface SeatMapper extends BaseMapper<SeatPO> {

    @Insert("""
            <script>
            INSERT INTO d_seat
              (id, program_id, category_id, show_time_id, seat_no, row_no, col_no, area, price,
               sell_status, version, create_time, update_time, deleted)
            VALUES
            <foreach collection="seats" item="s" separator=",">
              (#{s.id}, #{s.programId}, #{s.categoryId}, #{s.showTimeId}, #{s.seatNo}, #{s.rowNo}, #{s.colNo},
               #{s.area}, #{s.price}, 0, 0, NOW(), NOW(), 0)
            </foreach>
            </script>
            """)
    int insertBatch(@Param("seats") List<SeatPO> seats);

    @Update("""
            <script>
            UPDATE d_seat
               SET sell_status = 1,
                   order_number = #{orderNumber},
                   version = version + 1,
                   update_time = NOW()
             WHERE category_id = #{categoryId}
               AND show_time_id = #{showTimeId}
               AND deleted = 0
               AND sell_status = 0
               AND seat_no IN
               <foreach collection="seatNos" item="seatNo" open="(" separator="," close=")">#{seatNo}</foreach>
            </script>
            """)
    int lockSeats(@Param("categoryId") Long categoryId,
                  @Param("showTimeId") Long showTimeId,
                  @Param("seatNos") List<String> seatNos,
                  @Param("orderNumber") String orderNumber);

    @Update("""
            UPDATE d_seat
               SET sell_status = 2,
                   version = version + 1,
                   update_time = NOW()
             WHERE order_number = #{orderNumber}
               AND deleted = 0
               AND sell_status = 1
            """)
    int confirmSeats(@Param("orderNumber") String orderNumber);

    @Update("""
            UPDATE d_seat
               SET sell_status = 0,
                   order_number = NULL,
                   version = version + 1,
                   update_time = NOW()
             WHERE order_number = #{orderNumber}
               AND deleted = 0
               AND sell_status IN (1, 2)
            """)
    int releaseSeats(@Param("orderNumber") String orderNumber);

    @Update("""
            <script>
            UPDATE d_seat
               SET sell_status = 2,
                   order_number = #{orderNumber},
                   version = version + 1,
                   update_time = NOW()
             WHERE show_time_id = #{showTimeId}
               AND category_id = #{categoryId}
               AND deleted = 0
               AND sell_status = 0
               AND seat_no IN
               <foreach collection="seatNos" item="seatNo" open="(" separator="," close=")">#{seatNo}</foreach>
            </script>
            """)
    int sellSeats(@Param("categoryId") Long categoryId,
                  @Param("showTimeId") Long showTimeId,
                  @Param("seatNos") List<String> seatNos,
                  @Param("orderNumber") String orderNumber);

    @Update("""
            <script>
            UPDATE d_seat
               SET sell_status = 0,
                   order_number = NULL,
                   version = version + 1,
                   update_time = NOW()
             WHERE show_time_id = #{showTimeId}
               AND category_id = #{categoryId}
               AND order_number = #{orderNumber}
               AND deleted = 0
               AND sell_status IN (1, 2)
               AND seat_no IN
               <foreach collection="seatNos" item="seatNo" open="(" separator="," close=")">#{seatNo}</foreach>
            </script>
            """)
    int releaseSpecificSeats(@Param("categoryId") Long categoryId,
                             @Param("showTimeId") Long showTimeId,
                             @Param("seatNos") List<String> seatNos,
                             @Param("orderNumber") String orderNumber);
}
