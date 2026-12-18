package com.ticket.user.domain.model;

import java.time.LocalDateTime;

/**
 * 用户领域模型（与数据库 PO 隔离）。密码字段只保存 BCrypt 哈希，永远不要保存明文。
 *
 * @param id       雪花 ID
 * @param mobile   登录手机号，全局唯一；邮箱注册的用户为 null（d_user.mobile 允许 NULL）
 * @param password BCrypt 密码哈希
 * @param nickName 昵称
 * @param avatar   头像地址
 * @param email    邮箱，可为空；邮箱登录时使用，全局唯一
 * @param role     USER / ADMIN
 * @param status   1 启用、0 禁用
 * @param createTime 注册时间（风控新账号规则使用）
 */
public record User(
        Long id,
        String mobile,
        String password,
        String nickName,
        String avatar,
        String email,
        String role,
        Integer status,
        LocalDateTime createTime
) {

    public boolean isEnabled() {
        return status != null && status == 1;
    }

    public boolean isAdmin() {
        return "ADMIN".equals(role);
    }

    /** 资料更新后返回新实例，避免调用方误改已持久化状态 */
    public User withProfile(String newNickName, String newAvatar) {
        return new User(id, mobile, password, newNickName, newAvatar, email, role, status, createTime);
    }
}
