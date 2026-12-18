package com.ticket.user.application;

import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.context.UserContext;
import com.ticket.common.core.enums.UserRole;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.exception.NotFoundException;
import com.ticket.user.domain.model.User;
import com.ticket.user.domain.repository.LoginSessionRepository;
import com.ticket.user.domain.repository.UserRepository;
import com.ticket.user.application.UserAdminService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class UserAdminServiceImpl implements UserAdminService {

    private static final Logger log = LoggerFactory.getLogger(UserAdminServiceImpl.class);
    private static final int MAX_PAGE_SIZE = 100;

    private final UserRepository users;
    private final LoginSessionRepository sessions;

    public UserAdminServiceImpl(UserRepository users, LoginSessionRepository sessions) {
        this.users = users;
        this.sessions = sessions;
    }

    @Override
    public PageResult<User> searchUsers(String keyword, int page, int size) {
        UserContext.requireAdmin();
        int safePage = Math.max(page, 1);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        List<User> records = users.search(keyword, safePage, safeSize);
        long total = users.countSearch(keyword);
        return PageResult.of(records, total, safePage, safeSize);
    }

    /**
     * 角色变更后撤销目标用户全部会话，旧 JWT 里的角色声明立即失效，必须重新登录才会拿到新角色。
     * 禁止管理员修改自己的角色，避免误操作把最后一个管理员降级导致系统失去管理入口。
     */
    @Transactional(rollbackFor = Exception.class)
    @Override
    public User changeRole(Long userId, String role) {
        UserContext.requireAdmin();
        if (userId.equals(UserContext.getUserId())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不能修改当前登录账号的角色");
        }
        UserRole target;
        try {
            target = UserRole.valueOf(role == null ? "" : role.trim());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的用户角色");
        }
        User user = users.findById(userId).
                orElseThrow(() -> new NotFoundException(ResultCode.USER_NOT_FOUND));
        if (target.name().equals(user.role())) {
            return user;
        }
        users.updateRole(userId, target.name());
        sessions.revokeAll(userId);
        log.info("用户角色已调整 userId={} from={} to={} operator={}", userId, user.role(), target,
                UserContext.getUserId());
        return users.findById(userId).orElse(user);
    }
}
