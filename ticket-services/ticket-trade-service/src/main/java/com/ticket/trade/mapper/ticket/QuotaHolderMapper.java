package com.ticket.trade.mapper.ticket;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.ticket.trade.entity.ticket.QuotaHolder;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface QuotaHolderMapper extends BaseMapper<QuotaHolder> {

    /** 出票、人工补票与超时退款共用同一把票务库行锁，先加锁再读取最终结果。 */
    @Select("""
            SELECT id FROM d_ticket_quota_holder
            WHERE order_number = #{orderNumber} AND deleted = 0 ORDER BY id FOR UPDATE
            """)
    List<Long> lockOrderHolders(@Param("orderNumber") String orderNumber);

    /**
     * 窗口内关联该证件的账号数，并把当前账号并入统计（即使此前没有记录）。
     * 必须用 UNION 去重，直接在外部 +1 会把有历史记录的老账号重复计数。
     */
    @Select("""
            SELECT COUNT(DISTINCT t.user_id) FROM (
                SELECT user_id FROM d_ticket_quota_holder
                WHERE id_hash = #{idHash} AND create_time >= #{since} AND deleted = 0
                UNION
                SELECT #{currentUserId}
            ) t
            """)
    int countDistinctUsersByIdHashSince(@Param("idHash") String idHash,
                                        @Param("currentUserId") Long currentUserId,
                                        @Param("since") LocalDateTime since);

    @Select("""
            SELECT DISTINCT order_number FROM d_ticket_quota_holder
            WHERE state = 1 AND expire_at IS NOT NULL AND expire_at < #{now} AND deleted = 0
            ORDER BY order_number LIMIT #{limit}
            """)
    List<String> findExpiredHeldOrderNumbers(@Param("now") LocalDateTime now,
                                             @Param("limit") int limit);

    @Update("""
            UPDATE d_ticket_quota_holder SET expire_at = #{next}
            WHERE order_number = #{orderNumber} AND state = 1 AND expire_at < #{now} AND deleted = 0
            """)
    int deferExpiry(@Param("orderNumber") String orderNumber, @Param("now") LocalDateTime now,
                    @Param("next") LocalDateTime next);

    /** 条件更新保证并发释放/确认只有一个成功；成功后由调用方按“是否更新成功”决定是否扣减计数 */
    @Update("""
            UPDATE d_ticket_quota_holder
            SET state = #{toState}, expire_at = NULL, version = version + 1, update_time = NOW()
            WHERE id = #{id} AND state = #{fromState} AND deleted = 0
            """)
    int transitionState(@Param("id") Long id,
                        @Param("fromState") int fromState,
                        @Param("toState") int toState);

    @Update("""
            UPDATE d_ticket_quota_holder
            SET state = 2, expire_at = NULL, version = version + 1, update_time = NOW()
            WHERE id = #{id} AND deleted = 0
            """)
    int forceConfirmed(@Param("id") Long id);

    /** 改签额度迁移：已确认占位随票迁移到目标场次；条件更新防止并发重复迁移 */
    @Update("""
            UPDATE d_ticket_quota_holder
            SET show_time_id = #{toShowTimeId}, version = version + 1, update_time = NOW()
            WHERE id = #{id} AND show_time_id = #{fromShowTimeId} AND state = 2 AND deleted = 0
            """)
    int migrateShowTime(@Param("id") Long id,
                        @Param("fromShowTimeId") Long fromShowTimeId,
                        @Param("toShowTimeId") Long toShowTimeId);
}
