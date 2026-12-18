package com.ticket.ticket.application;

import com.ticket.api.user.client.UserClient;
import com.ticket.api.user.dto.UserDTO;
import com.ticket.common.core.api.RemoteResults;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.TicketVerifierAssignment;
import com.ticket.ticket.domain.repository.TicketVerifierAssignmentRepository;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 核销员场次授权管理（仅 ADMIN）：只允许给 CHECKER/ADMIN 角色授权，停用授权不影响历史核销记录。
 */
@Service
public class TicketVerifierAssignmentService {

    private final TicketVerifierAssignmentRepository assignments;
    private final UserClient userClient;

    public TicketVerifierAssignmentService(TicketVerifierAssignmentRepository assignments, UserClient userClient) {
        this.assignments = assignments;
        this.userClient = userClient;
    }

    public List<TicketVerifierAssignment> list(Long userId) {
        UserContext.requireAdmin();
        return assignments.list(userId);
    }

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
        Optional<TicketVerifierAssignment> existing = assignments.findByScope(userId, scopeProgram, scopeShowTime);
        if (existing.isPresent()) {
            assignments.updateEnabled(existing.get().id(), 1);
            return new TicketVerifierAssignment(existing.get().id(), existing.get().userId(),
                    existing.get().programId(), existing.get().showTimeId(), 1, existing.get().createdBy(),
                    existing.get().createTime());
        }
        TicketVerifierAssignment assignment = new TicketVerifierAssignment(null, userId, scopeProgram,
                scopeShowTime, 1, UserContext.requireUserId(), LocalDateTime.now());
        assignments.insert(assignment);
        return assignments.findByScope(userId, scopeProgram, scopeShowTime).orElse(assignment);
    }

    public TicketVerifierAssignment disable(Long id) {
        UserContext.requireAdmin();
        TicketVerifierAssignment assignment = assignments.findById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "核销授权记录不存在"));
        assignments.updateEnabled(id, 0);
        return new TicketVerifierAssignment(assignment.id(), assignment.userId(), assignment.programId(),
                assignment.showTimeId(), 0, assignment.createdBy(), assignment.createTime());
    }
}
