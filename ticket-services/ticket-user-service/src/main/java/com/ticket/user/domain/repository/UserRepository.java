package com.ticket.user.domain.repository;

import com.ticket.user.domain.model.User;

import java.util.Optional;
import java.util.List;

/**
 * 用户仓储。接口定义在领域层，实现放在 infrastructure，保证领域层不依赖 MyBatis。
 * <p>
 * 登录账号支持手机号与邮箱两种：d_user.mobile / d_user.email 各自唯一，
 * 邮箱注册的用户 mobile 为 NULL（唯一索引允许多个 NULL），因此两个查询方法都要保留。
 * </p>
 */
public interface UserRepository {

    Optional<User> findById(Long id);

    Optional<User> lockById(Long id);

    void updatePassword(Long id, String encodedPassword);

    void updateStatus(Long id, int status);

    /** 按手机号查询；邮箱注册的用户没有手机号，不会命中 */
    Optional<User> findByMobile(String mobile);

    /** 按邮箱查询；邮箱统一小写存储 / 查询，避免大小写导致登录失败 */
    Optional<User> findByEmail(String email);

    boolean existsByMobile(String mobile);

    boolean existsByEmail(String email);

    void save(User user);

    /** 只更新可编辑字段，手机号/邮箱/密码不允许通过资料接口修改 */
    void updateProfile(Long id, String nickName, String avatar);

    List<User> search(String keyword, int page, int size);

    long countSearch(String keyword);

    void updateRole(Long id, String role);
}
