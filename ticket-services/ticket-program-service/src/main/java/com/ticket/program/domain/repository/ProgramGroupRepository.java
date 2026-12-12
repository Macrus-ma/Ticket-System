package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.ProgramGroup;

import java.util.List;
import java.util.Optional;

/**
 * 节目分组仓储。分组是低频变更的小表，直接查库即可，不引入缓存。
 */
public interface ProgramGroupRepository {

    /** 全部分组，按 sort 升序；是否启用由应用层过滤（管理端也需要看到停用分组） */
    List<ProgramGroup> findAll();

    Optional<ProgramGroup> findById(Long id);

    void insert(ProgramGroup group);

    void update(ProgramGroup group);

    /**
     * 只改上下架状态，避免整行覆盖把并发编辑过的名称/排序冲掉。
     *
     * @return 是否命中记录（区分“分组不存在”与“状态本来就相同”）
     */
    boolean updateStatus(Long id, Integer status);

    /** 逻辑删除。返回是否命中记录。 */
    boolean deleteById(Long id);
}
