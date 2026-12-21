package com.ticket.user.service.account;

import com.ticket.common.core.api.PageResult;
import com.ticket.user.entity.account.User;

/**
 * 用户管理端能力：搜索用户与调整角色（USER / CHECKER / ADMIN）。
 */
public interface UserAdminService {

    PageResult<User> searchUsers(String keyword, int page, int size);

    User changeRole(Long userId, String role);
}
