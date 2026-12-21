package com.ticket.trade.mapper.ticket;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface QuotaIdentityMapper {

    /** 与账号用量行同理，避免 INSERT IGNORE 共享锁升级与后续 UPDATE 形成死锁。 */
    @Insert("""
            INSERT INTO d_ticket_quota_identity
                (show_time_id, id_hash, used_count, version, create_time, update_time)
            VALUES (#{showTimeId}, #{idHash}, 0, 0, NOW(), NOW())
            ON DUPLICATE KEY UPDATE update_time = update_time
            """)
    int ensureRow(@Param("showTimeId") Long showTimeId,
                  @Param("idHash") String idHash);

    @Update("""
            UPDATE d_ticket_quota_identity
            SET used_count = used_count + #{quantity}, version = version + 1, update_time = NOW()
            WHERE show_time_id = #{showTimeId} AND id_hash = #{idHash}
              AND used_count + #{quantity} <= #{limit}
            """)
    int increase(@Param("showTimeId") Long showTimeId,
                 @Param("idHash") String idHash,
                 @Param("quantity") int quantity,
                 @Param("limit") int limit);

    @Update("""
            UPDATE d_ticket_quota_identity
            SET used_count = GREATEST(used_count - #{quantity}, 0), version = version + 1, update_time = NOW()
            WHERE show_time_id = #{showTimeId} AND id_hash = #{idHash}
            """)
    int decrease(@Param("showTimeId") Long showTimeId,
                 @Param("idHash") String idHash,
                 @Param("quantity") int quantity);

    @Select("""
            SELECT COALESCE(MAX(used_count), 0) FROM d_ticket_quota_identity
            WHERE show_time_id = #{showTimeId} AND id_hash = #{idHash}
            """)
    int findUsedCount(@Param("showTimeId") Long showTimeId,
                      @Param("idHash") String idHash);
}
