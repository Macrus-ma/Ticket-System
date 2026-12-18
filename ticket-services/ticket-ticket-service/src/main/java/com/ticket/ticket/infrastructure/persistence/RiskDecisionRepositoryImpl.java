package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.RiskDecisionLog;
import com.ticket.ticket.domain.model.RiskDecisionQuery;
import com.ticket.ticket.domain.repository.RiskDecisionRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.RiskDecisionMapper;
import com.ticket.ticket.infrastructure.persistence.po.RiskDecisionPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public class RiskDecisionRepositoryImpl implements RiskDecisionRepository {

    private final RiskDecisionMapper decisions;

    public RiskDecisionRepositoryImpl(RiskDecisionMapper decisions) {
        this.decisions = decisions;
    }

    @Override
    public void insert(RiskDecisionLog log) {
        RiskDecisionPO po = new RiskDecisionPO();
        po.setId(log.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : log.id());
        po.setOrderNumber(log.orderNumber());
        po.setUserId(log.userId());
        po.setDecision(log.decision());
        po.setRuleHits(log.ruleHits());
        po.setClientIp(log.clientIp());
        po.setDeviceHash(log.deviceHash());
        po.setCaptchaVerified(log.captchaVerified() ? 1 : 0);
        po.setCreateTime(log.createTime() == null ? LocalDateTime.now() : log.createTime());
        decisions.insert(po);
    }

    @Override
    public int countByClientIpSince(String clientIp, LocalDateTime since) {
        return decisions.countByClientIpSince(clientIp, since);
    }

    @Override
    public int countDistinctUsersByDeviceSince(String deviceHash, Long currentUserId, LocalDateTime since) {
        return decisions.countDistinctUsersByDeviceSince(deviceHash, currentUserId, since);
    }

    @Override
    public PageResult<RiskDecisionLog> page(RiskDecisionQuery query, int page, int size) {
        LambdaQueryWrapper<RiskDecisionPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(query.userId() != null, RiskDecisionPO::getUserId, query.userId()).
                eq(query.orderNumber() != null && !query.orderNumber().isBlank(),
                        RiskDecisionPO::getOrderNumber, query.orderNumber()).
                eq(query.decision() != null && !query.decision().isBlank(),
                        RiskDecisionPO::getDecision, query.decision()).
                ge(query.from() != null, RiskDecisionPO::getCreateTime, query.from()).
                le(query.to() != null, RiskDecisionPO::getCreateTime, query.to()).
                orderByDesc(RiskDecisionPO::getCreateTime).
                orderByDesc(RiskDecisionPO::getId);
        Page<RiskDecisionPO> result = decisions.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(result.getRecords().stream().map(this::toDomain).toList(),
                result.getTotal(), page, size);
    }

    private RiskDecisionLog toDomain(RiskDecisionPO po) {
        return new RiskDecisionLog(po.getId(), po.getOrderNumber(), po.getUserId(), po.getDecision(),
                po.getRuleHits(), po.getClientIp(), po.getDeviceHash(),
                po.getCaptchaVerified() != null && po.getCaptchaVerified() == 1, po.getCreateTime());
    }
}
