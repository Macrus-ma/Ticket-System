package com.ticket.user.domain.repository;

import com.ticket.user.domain.model.User;

import java.util.Optional;

/**
 * 用户仓储。接口定义在领域层，实现放在 infrastructure，保证领域层不依赖 MyBatis。
 */
public interface UserRepository {

    Optional<User> findById(Long id);

    Optional<User> findByMobile(String mobile);

    boolean existsByMobile(String mobile);

    void save(User user);

    /** 只更新可编辑字段，手机号/密码不允许通过资料接口修改 */
    void updateProfile(Long id, String nickName, String avatar);
}
