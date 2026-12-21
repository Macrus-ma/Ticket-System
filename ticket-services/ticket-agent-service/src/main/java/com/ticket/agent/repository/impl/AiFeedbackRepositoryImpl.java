package com.ticket.agent.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ticket.agent.converter.AiFeedbackConverter;
import com.ticket.agent.entity.AiFeedback;
import com.ticket.agent.entity.po.AiFeedbackPO;
import com.ticket.agent.mapper.AiFeedbackMapper;
import com.ticket.agent.repository.AiFeedbackRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * 用户反馈仓储实现：查询数量由服务层限制，业务层不感知 MyBatis。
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
