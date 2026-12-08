package com.ticket.program.domain.repository;

import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;

import java.util.List;
import java.util.Optional;

/**
 * 节目读缓存端口（Caffeine 本地 + Redis 二级）。
 * <p>
 * 缓存值直接使用 ticket-api 的只读 DTO：它已是跨服务契约的一部分，再复制一套缓存视图模型没有收益。
 * 实现层必须保证缓存不可用时“降级为未命中”，不能因为 Redis 故障阻塞详情查询。
 */
public interface ProgramCacheRepository {

    Optional<ProgramDTO> getDetail(Long programId);

    void putDetail(ProgramDTO detail);

    void evictDetail(Long programId);

    Optional<List<TicketCategoryDTO>> getCategories(Long programId);

    void putCategories(Long programId, List<TicketCategoryDTO> categories);

    void evictCategories(Long programId);
}
