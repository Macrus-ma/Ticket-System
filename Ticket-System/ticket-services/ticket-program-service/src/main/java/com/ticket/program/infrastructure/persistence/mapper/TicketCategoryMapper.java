package com.ticket.program.infrastructure.persistence.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.program.infrastructure.persistence.po.TicketCategoryPO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 票档表 Mapper。库存增减必须用带 remain_stock 条件的 CAS SQL，影响行数才能作为并发安全的判据；
 * 自定义 SQL 不会被逻辑删除插件改写，所以显式带上 deleted = 0。
 */
@Mapper
public interface TicketCategoryMapper extends BaseMapper<TicketCategoryPO> {

    @Select("SELECT id FROM d_ticket_category WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    Long lockById(Long id);

    @Update("""
            UPDATE d_ticket_category
               SET remain_stock = remain_stock - #{quantity},
                   version = version + 1
             WHERE id = #{id}
               AND remain_stock >= #{quantity}
               AND status = 1
               AND deleted = 0
            """)
    int deductStock(@Param("id") Long id, @Param("quantity") int quantity);

    @Update("""
            UPDATE d_ticket_category
               SET remain_stock = remain_stock + #{quantity},
                   version = version + 1
             WHERE id = #{id}
               AND remain_stock + #{quantity} <= total_stock
               AND deleted = 0
            """)
    int increaseStock(@Param("id") Long id, @Param("quantity") int quantity);
}
