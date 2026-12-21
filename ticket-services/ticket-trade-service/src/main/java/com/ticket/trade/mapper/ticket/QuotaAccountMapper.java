package com.ticket.trade.mapper.ticket;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface QuotaAccountMapper {

    /**
     * 必须用 ON DUPLICATE KEY UPDATE 直接拿排他锁：INSERT IGNORE 命中已有行时先拿共享锁，
     * 随后的 UPDATE 再升级排他锁，单账号高并发下多个事务会形成共享锁互相等待的死锁环。
     */
    @Insert("""
            INSERT INTO d_ticket_quota_account
                (show_time_id, user_id, used_count, version, create_time, update_time)
            VALUES (#{showTimeId}, #{userId}, 0, 0, NOW(), NOW())
            ON DUPLICATE KEY UPDATE update_time = update_time
            """)
    int ensureRow(@Param("showTimeId") Long showTimeId,
                  @Param("userId") Long userId);

    /**
     * 原子增加用量并检查上限：并发请求在行锁上串行，条件不满足时影响 0 行，不需要额外加锁。
     */
    @Update("""
            UPDATE d_ticket_quota_account
            SET used_count = used_count + #{quantity}, version = version + 1, update_time = NOW()
            WHERE show_time_id = #{showTimeId} AND user_id = #{userId}
              AND used_count + #{quantity} <= #{limit}
            """)
    int increase(@Param("showTimeId") Long showTimeId,
                 @Param("userId") Long userId,
                 @Param("quantity") int quantity,
                 @Param("limit") int limit);

    @Update("""
            UPDATE d_ticket_quota_account
            SET used_count = GREATEST(used_count - #{quantity}, 0), version = version + 1, update_time = NOW()
            WHERE show_time_id = #{showTimeId} AND user_id = #{userId}
            """)
    int decrease(@Param("showTimeId") Long showTimeId,
                 @Param("userId") Long userId,
                 @Param("quantity") int quantity);

    @Select("""
            SELECT COALESCE(MAX(used_count), 0) FROM d_ticket_quota_account
            WHERE show_time_id = #{showTimeId} AND user_id = #{userId}
            """)
    int findUsedCount(@Param("showTimeId") Long showTimeId,
                      @Param("userId") Long userId);
}
