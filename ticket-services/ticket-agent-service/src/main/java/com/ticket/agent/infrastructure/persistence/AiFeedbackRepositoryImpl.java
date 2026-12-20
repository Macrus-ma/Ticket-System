package com.ticket.agent.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.domain.model.AiFeedback;
import com.ticket.agent.domain.repository.AiFeedbackRepository;
import com.ticket.agent.infrastructure.persistence.converter.AiFeedbackConverter;
import com.ticket.agent.infrastructure.persistence.mapper.AiFeedbackMapper;
import com.ticket.agent.infrastructure.persistence.po.AiFeedbackPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 用户反馈仓储实现：limit 在应用侧收敛，领域层不感知 MyBatis。
 */
@Repository
@RequiredArgsConstructor
public class AiFeedbackRepositoryImpl implements AiFeedbackRepository {

    private final AiFeedbackMapper aiFeedbackMapper;
    private final AiFeedbackConverter aiFeedbackConverter;

    @Override
    public void save(AiFeedback feedback) {
        AiFeedbackPO po = aiFeedbackConverter.toPO(feedback);
        aiFeedbackMapper.insert(po);
    }

    @Override
    public List<AiFeedback> listByUser(Long userId, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<AiFeedbackPO> rows = aiFeedbackMapper.selectList(new LambdaQueryWrapper<AiFeedbackPO>().
                eq(AiFeedbackPO::getUserId, userId).
                orderByDesc(AiFeedbackPO::getCreateTime, AiFeedbackPO::getId).
                last("LIMIT " + safeLimit));
        return rows.stream().map(aiFeedbackConverter::toDomain).toList();
    }

    @Override
    public List<AiFeedback> listLatest(int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 100));
        List<AiFeedbackPO> rows = aiFeedbackMapper.selectList(new LambdaQueryWrapper<AiFeedbackPO>().
                orderByDesc(AiFeedbackPO::getCreateTime, AiFeedbackPO::getId).
                last("LIMIT " + safeLimit));
        return rows.stream().map(aiFeedbackConverter::toDomain).toList();
    }
}
