package com.ticket.ticket.infrastructure.persistence;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.TicketVerifierAssignment;
import com.ticket.ticket.domain.repository.TicketVerifierAssignmentRepository;
import com.ticket.ticket.infrastructure.persistence.mapper.TicketVerifierAssignmentMapper;
import com.ticket.ticket.infrastructure.persistence.po.TicketVerifierAssignmentPO;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Repository
public class TicketVerifierAssignmentRepositoryImpl implements TicketVerifierAssignmentRepository {

    private final TicketVerifierAssignmentMapper assignments;

    public TicketVerifierAssignmentRepositoryImpl(TicketVerifierAssignmentMapper assignments) {
        this.assignments = assignments;
    }

    @Override
    public Optional<TicketVerifierAssignment> findById(Long id) {
        return Optional.ofNullable(assignments.selectById(id)).map(this::toDomain);
    }

    @Override
    public Optional<TicketVerifierAssignment> findByScope(Long userId, Long programId, Long showTimeId) {
        return Optional.ofNullable(assignments.selectOne(Wrappers.<TicketVerifierAssignmentPO>lambdaQuery().
                eq(TicketVerifierAssignmentPO::getUserId, userId).
                eq(TicketVerifierAssignmentPO::getProgramId, programId).
                eq(TicketVerifierAssignmentPO::getShowTimeId, showTimeId))).map(this::toDomain);
    }

    @Override
    public boolean existsActive(Long userId, Long programId, Long showTimeId) {
        return assignments.exists(Wrappers.<TicketVerifierAssignmentPO>lambdaQuery().
                eq(TicketVerifierAssignmentPO::getUserId, userId).
                eq(TicketVerifierAssignmentPO::getEnabled, 1).
                and(scope -> scope.eq(TicketVerifierAssignmentPO::getProgramId, 0L)
                        .or().eq(TicketVerifierAssignmentPO::getProgramId, programId)).
                and(scope -> scope.eq(TicketVerifierAssignmentPO::getShowTimeId, 0L)
                        .or().eq(TicketVerifierAssignmentPO::getShowTimeId, showTimeId)));
    }

    @Override
    public void insert(TicketVerifierAssignment assignment) {
        TicketVerifierAssignmentPO po = new TicketVerifierAssignmentPO();
        po.setId(assignment.id() == null ? SnowflakeIdGenerator.getInstance().nextId() : assignment.id());
        po.setUserId(assignment.userId());
        po.setProgramId(assignment.programId());
        po.setShowTimeId(assignment.showTimeId());
        po.setEnabled(assignment.enabled());
        po.setCreatedBy(assignment.createdBy());
        po.setCreateTime(assignment.createTime() == null ? LocalDateTime.now() : assignment.createTime());
        assignments.insert(po);
    }

    @Override
    public void updateEnabled(Long id, int enabled) {
        TicketVerifierAssignmentPO change = new TicketVerifierAssignmentPO();
        change.setId(id);
        change.setEnabled(enabled);
        assignments.updateById(change);
    }

    @Override
    public List<TicketVerifierAssignment> list(Long userId) {
        return assignments.selectList(Wrappers.<TicketVerifierAssignmentPO>lambdaQuery().
                        eq(userId != null, TicketVerifierAssignmentPO::getUserId, userId).
                        orderByDesc(TicketVerifierAssignmentPO::getId)).
                stream().
                map(this::toDomain).
                toList();
    }

    private TicketVerifierAssignment toDomain(TicketVerifierAssignmentPO po) {
        return new TicketVerifierAssignment(po.getId(), po.getUserId(), po.getProgramId(), po.getShowTimeId(),
                po.getEnabled(), po.getCreatedBy(), po.getCreateTime());
    }
}
