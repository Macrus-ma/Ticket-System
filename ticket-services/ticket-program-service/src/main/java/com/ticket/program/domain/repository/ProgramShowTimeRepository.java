package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.ProgramShowTime;

import java.util.List;
import java.util.Optional;

/**
 * 演出场次仓储。场次是低频读写的展示数据，直接查库即可，不引入缓存。
 */
public interface ProgramShowTimeRepository {

    Optional<ProgramShowTime> findById(Long id);

    /** 某节目的全部场次，按 show_time 升序；是否启用由应用层过滤 */
    List<ProgramShowTime> findByProgramId(Long programId);

    void insert(ProgramShowTime showTime);

    void update(ProgramShowTime showTime);

    /**
     * 只改上下架状态，避免整行覆盖把并发编辑过的开演时间冲掉。
     *
     * @return 是否命中记录（区分“场次不存在”与“状态本来就相同”）
     */
    boolean updateStatus(Long id, Integer status);

    /** 逻辑删除。返回是否命中记录。 */
    boolean deleteById(Long id);
}
