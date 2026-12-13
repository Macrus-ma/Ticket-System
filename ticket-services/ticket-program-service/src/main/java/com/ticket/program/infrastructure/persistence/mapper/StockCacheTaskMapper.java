package com.ticket.program.infrastructure.persistence.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface StockCacheTaskMapper {

    @Insert("""
            INSERT INTO d_stock_cache_task (category_id, show_time_id, revision, applied_revision)
            VALUES (#{categoryId}, #{showTimeId}, 1, 0)
            ON DUPLICATE KEY UPDATE revision = revision + 1
            """)
    void enqueue(
            @Param("categoryId") Long categoryId,
            @Param("showTimeId") Long showTimeId);

    @Select("""
            SELECT category_id, show_time_id, revision FROM d_stock_cache_task
            WHERE applied_revision < revision ORDER BY update_time, category_id LIMIT 100
            """)
    List<Task> findDue();

    @Update("""
            UPDATE d_stock_cache_task SET applied_revision = #{revision}
            WHERE category_id = #{categoryId} AND revision = #{revision}
            """)
    void acknowledge(
            @Param("categoryId") Long categoryId,
            @Param("revision") long revision);

    record Task(Long categoryId, Long showTimeId, long revision) {
    }
}
