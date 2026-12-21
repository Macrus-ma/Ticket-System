package com.ticket.notification.repository.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.common.core.api.PageResult;
import com.ticket.notification.entity.NotificationAudit;
import com.ticket.notification.enums.NotificationAuditAction;
import com.ticket.notification.enums.NotificationAuditResult;
import com.ticket.notification.mapper.NotificationAuditMapper;
import com.ticket.notification.repository.NotificationAuditRepository;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;

@Repository
public class NotificationAuditRepositoryImpl extends ServiceImpl<NotificationAuditMapper, NotificationAudit>
        implements NotificationAuditRepository {

    @Override
    public PageResult<NotificationAudit> page(int page, int size, NotificationAuditAction action,
                                              NotificationAuditResult result, Long operatorId) {
        LambdaQueryWrapper<NotificationAudit> wrapper = Wrappers.lambdaQuery();
        wrapper.eq(action != null, NotificationAudit::getAction, action).
                eq(result != null, NotificationAudit::getResult, result).
                eq(operatorId != null, NotificationAudit::getOperatorId, operatorId).
                orderByDesc(NotificationAudit::getCreateTime).
                orderByDesc(NotificationAudit::getId);
        Page<NotificationAudit> pageResult = baseMapper.selectPage(new Page<>(page, size), wrapper);
        return PageResult.of(pageResult.getRecords(), pageResult.getTotal(), page, size);
    }

    @Override
    public long countBefore(LocalDateTime cutoff) {
        return baseMapper.selectCount(Wrappers.<NotificationAudit>lambdaQuery().
                lt(NotificationAudit::getCreateTime, cutoff));
    }

    @Override
    public long deleteBefore(LocalDateTime cutoff) {
        return baseMapper.delete(Wrappers.<NotificationAudit>lambdaQuery().
                lt(NotificationAudit::getCreateTime, cutoff));
    }
}
