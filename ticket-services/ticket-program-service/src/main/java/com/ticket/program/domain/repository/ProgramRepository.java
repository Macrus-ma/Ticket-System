package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.Program;

import java.util.List;
import java.util.Optional;

/**
 * 节目仓储。列表查询直接走 MySQL（keyword 用 LIKE），不引入 ES，保持实现简单可验收。
 */
public interface ProgramRepository {

    Optional<Program> findById(Long id);

    /**
     * 分页查询。sort 只接受白名单值（showTime/priceAsc/priceDesc），由实现层兜底为默认排序。
     */
    List<Program> findPage(Long cityId, Long categoryId, String keyword, String sort, int offset, int limit);

    long count(Long cityId, Long categoryId, String keyword);

    /**
     * 供 AI 工具使用的搜索：仅返回在售且未开演的节目。
     */
    List<Program> searchOnSale(Long cityId, String keyword, int offset, int limit);

    /** 全量节目（搜索索引重建用） */
    List<Program> findAll();

    /** 全量节目 ID（布隆过滤器预热用，只查 id 列，避免把整行数据加载进内存） */
    List<Long> findAllIds();

    void insert(Program program);

    void update(Program program);

    /**
     * 上下架。返回是否命中记录（区分“节目不存在”与“状态本来就相同”）。
     */
    boolean updateStatus(Long id, Integer status);
}
