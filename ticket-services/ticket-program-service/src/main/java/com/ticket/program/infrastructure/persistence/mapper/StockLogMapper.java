package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.StockLogPO;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 库存流水 Mapper。
 */
@Mapper
public interface StockLogMapper extends BaseMapper<StockLogPO> {

    @Select("""
            SELECT l.* FROM d_stock_log l
            WHERE l.type = 1 AND l.deleted = 0 AND l.create_time <= #{through}
                AND (l.create_time > #{afterTime} OR (l.create_time = #{afterTime} AND l.id > #{afterId}))
                AND NOT EXISTS (SELECT 1 FROM d_stock_log r
                                WHERE r.order_number = l.order_number AND r.type = 2 AND r.deleted = 0)
            ORDER BY l.create_time, l.id LIMIT 100
            """)
    List<StockLogPO> findUnreleased(@Param("through") LocalDateTime through,
                                   @Param("afterTime") LocalDateTime afterTime,
                                   @Param("afterId") long afterId);

    @Insert("""
            <script>
            INSERT INTO d_stock_log
                (id, order_number, operation_id, program_id, category_id, show_time_id, show_time,
                 category_name, unit_price, quantity, type, remain_after, seat_mode, seat_info)
            VALUES
            <foreach collection="logs" item="log" separator=",">
                (#{log.id}, #{log.orderNumber}, #{log.operationId}, #{log.programId}, #{log.categoryId},
                 #{log.showTimeId}, #{log.showTime}, #{log.categoryName}, #{log.unitPrice}, #{log.quantity},
                 #{log.type}, #{log.remainAfter}, #{log.seatMode}, #{log.seatInfo})
            </foreach>
            </script>
            """)
    int insertBatch(@Param("logs") List<StockLogPO> logs);
}
