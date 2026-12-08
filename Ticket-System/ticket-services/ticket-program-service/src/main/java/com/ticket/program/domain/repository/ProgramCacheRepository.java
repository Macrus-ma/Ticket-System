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

    /** 删除详情缓存：本机 L1 + Redis L2，并广播其他实例清理 L1 */
    void evictDetail(Long programId);

    Optional<List<TicketCategoryDTO>> getCategories(Long programId);

    void putCategories(Long programId, List<TicketCategoryDTO> categories);

    /** 删除票档缓存：本机 L1 + Redis L2，并广播其他实例清理 L1 */
    void evictCategories(Long programId);

    /** 是否命中了空值缓存（布隆放行但数据库确实不存在） */
    boolean isMissing(Long programId);

    /** 标记空值缓存，短 TTL 内不再重复回源数据库 */
    void markMissing(Long programId);

    /** 只清理本机 L1：供跨实例失效广播的监听器调用，L2 由写实例负责删除 */
    void evictLocal(Long programId);
}
