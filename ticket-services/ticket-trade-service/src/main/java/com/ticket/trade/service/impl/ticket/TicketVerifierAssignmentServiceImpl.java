package com.ticket.trade.service.impl.ticket;

import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.TicketVerifierAssignment;
import com.ticket.trade.repository.ticket.TicketVerifierAssignmentRepository;
import com.ticket.trade.service.ticket.TicketVerifierAssignmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 核销员场次授权管理（仅 ADMIN）：只允许给 CHECKER/ADMIN 角色授权，停用授权不影响历史核销记录。
 */
@Service
@RequiredArgsConstructor
public class TicketVerifierAssignmentServiceImpl implements TicketVerifierAssignmentService {

    private final TicketVerifierAssignmentRepository ticketVerifierAssignmentRepository;
    private final UserClient userClient;

    @Override
    public List<TicketVerifierAssignment> list(Long userId) {
        UserContext.requireAdmin();
        return ticketVerifierAssignmentRepository.list(userId);
    }

    @Override
    public TicketVerifierAssignment grant(Long userId, Long programId, Long showTimeId) {
        UserContext.requireAdmin();
        if (userId == null) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "核销员用户ID不能为空");
        }
        long scopeProgram = programId == null ? 0L : programId;
        long scopeShowTime = showTimeId == null ? 0L : showTimeId;
        if (scopeProgram < 0 || scopeShowTime < 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "授权范围不合法");
        }
        UserDTO user = RemoteResults.requireSuccess(userClient.getUser(userId));
        if (user == null) {
            throw new BusinessException(ResultCode.USER_NOT_FOUND, "用户不存在");
        }
        if (!"CHECKER".equals(user.role()) && !"ADMIN".equals(user.role())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "只能给核销员或管理员授予核销权限");
        }
        Optional<TicketVerifierAssignment> existing = ticketVerifierAssignmentRepository.findByScope(userId, scopeProgram, scopeShowTime);
        if (existing.isPresent()) {
            ticketVerifierAssignmentRepository.updateEnabled(existing.get().getId(), 1);
            existing.get().setEnabled(1);
            return existing.get();
        }
        TicketVerifierAssignment assignment = TicketVerifierAssignment.builder().
                userId(userId).
                programId(scopeProgram).
                showTimeId(scopeShowTime).
                enabled(1).
                createdBy(UserContext.requireUserId()).
                createTime(LocalDateTime.now()).
                build();
        ticketVerifierAssignmentRepository.save(assignment);
        return ticketVerifierAssignmentRepository.findByScope(userId, scopeProgram, scopeShowTime).orElse(assignment);
    }

    @Override
    public TicketVerifierAssignment disable(Long id) {
        UserContext.requireAdmin();
        TicketVerifierAssignment assignment = ticketVerifierAssignmentRepository.getOptById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "核销授权记录不存在"));
        ticketVerifierAssignmentRepository.updateEnabled(id, 0);
        assignment.setEnabled(0);
        return assignment;
    }
}
