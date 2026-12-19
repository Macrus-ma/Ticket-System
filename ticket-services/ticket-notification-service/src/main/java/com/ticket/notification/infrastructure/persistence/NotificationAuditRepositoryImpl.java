package com.ticket.notification.infrastructure.persistence;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.notification.domain.model.NotificationAudit;
import com.ticket.notification.domain.model.NotificationAuditAction;
import com.ticket.notification.domain.model.NotificationAuditResult;
import com.ticket.notification.domain.model.NotificationAuditTargetType;
import com.ticket.notification.domain.repository.NotificationAuditRepository;
import com.ticket.notification.infrastructure.persistence.mapper.NotificationAuditMapper;
import com.ticket.notification.infrastructure.persistence.po.NotificationAuditPO;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
@RequiredArgsConstructor
public class NotificationAuditRepositoryImpl implements NotificationAuditRepository {

    private final NotificationAuditMapper audits;

    @Override
    public void insert(NotificationAudit audit) {
        NotificationAuditPO po = new NotificationAuditPO();
        po.setId(audit.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : audit.id());
        po.setOperatorId(audit.operatorId());
        po.setAction(audit.action().name());
        po.setTargetType(audit.targetType().name());
        po.setTargetId(audit.targetId());
        po.setResult(audit.result().name());
        po.setBeforeState(audit.beforeState());
        po.setAfterState(audit.afterState());
        po.setDetail(audit.detail());
        po.setCreateTime(audit.createTime() == null ? LocalDateTime.now() : audit.createTime());
        audits.insert(po);
    }

    @Override
    public PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                              NotificationAuditResult result, Long operatorId) {
        LambdaQueryWrapper<NotificationAuditPO> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(action != null, NotificationAuditPO::getAction, action == null ? null : action.name()).
                eq(result != null, NotificationAuditPO::getResult, result == null ? null : result.name()).
                eq(operatorId != null, NotificationAuditPO::getOperatorId, operatorId).
                orderByDesc(NotificationAuditPO::getCreateTime).
                orderByDesc(NotificationAuditPO::getId);
        Page<NotificationAuditPO> pageResult = audits.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(pageResult.getRecords().stream().map(this::toDomain).toList(),
                pageResult.getTotal(), page, size);
    }

    @Override
    public long countBefore(LocalDateTime cutoff) {
        return audits.selectCount(Wrappers.<NotificationAuditPO>lambdaQuery().
                lt(NotificationAuditPO::getCreateTime, cutoff));
    }

    @Override
    public long deleteBefore(LocalDateTime cutoff) {
        return audits.delete(Wrappers.<NotificationAuditPO>lambdaQuery().
                lt(NotificationAuditPO::getCreateTime, cutoff));
    }

    private NotificationAudit toDomain(NotificationAuditPO po) {
        return new NotificationAudit(
                po.getId(),
                po.getOperatorId(),
                NotificationAuditAction.valueOf(po.getAction()),
                NotificationAuditTargetType.valueOf(po.getTargetType()),
                po.getTargetId(),
                NotificationAuditResult.valueOf(po.getResult()),
                po.getBeforeState(),
                po.getAfterState(),
                po.getDetail(),
                po.getCreateTime());
    }
}
