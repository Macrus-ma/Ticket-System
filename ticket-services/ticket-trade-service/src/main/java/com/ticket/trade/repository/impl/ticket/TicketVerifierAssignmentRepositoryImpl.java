package com.ticket.trade.repository.impl.ticket;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ticket.trade.entity.ticket.TicketVerifierAssignment;
import com.ticket.trade.mapper.ticket.TicketVerifierAssignmentMapper;
import com.ticket.trade.repository.ticket.TicketVerifierAssignmentRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public class TicketVerifierAssignmentRepositoryImpl
        extends ServiceImpl<TicketVerifierAssignmentMapper, TicketVerifierAssignment>
        implements TicketVerifierAssignmentRepository {

    @Override
    public Optional<TicketVerifierAssignment> findByScope(Long userId, Long programId, Long showTimeId) {
        return Optional.ofNullable(baseMapper.selectOne(Wrappers.<TicketVerifierAssignment>lambdaQuery().
                eq(TicketVerifierAssignment::getUserId, userId).
                eq(TicketVerifierAssignment::getProgramId, programId).
                eq(TicketVerifierAssignment::getShowTimeId, showTimeId)));
    }

    @Override
    public boolean existsActive(Long userId, Long programId, Long showTimeId) {
        return baseMapper.exists(Wrappers.<TicketVerifierAssignment>lambdaQuery().
                eq(TicketVerifierAssignment::getUserId, userId).
                eq(TicketVerifierAssignment::getEnabled, 1).
                and(scope -> scope.eq(TicketVerifierAssignment::getProgramId, 0L).
                        or().eq(TicketVerifierAssignment::getProgramId, programId)).
                and(scope -> scope.eq(TicketVerifierAssignment::getShowTimeId, 0L).
                        or().eq(TicketVerifierAssignment::getShowTimeId, showTimeId)));
    }

    @Override
    public void updateEnabled(Long id, int enabled) {
        baseMapper.update(null, Wrappers.<TicketVerifierAssignment>lambdaUpdate().
                eq(TicketVerifierAssignment::getId, id).
                set(TicketVerifierAssignment::getEnabled, enabled));
    }

    @Override
    public List<TicketVerifierAssignment> list(Long userId) {
        return baseMapper.selectList(Wrappers.<TicketVerifierAssignment>lambdaQuery().
                eq(userId != null, TicketVerifierAssignment::getUserId, userId).
                orderByDesc(TicketVerifierAssignment::getId));
    }
}
