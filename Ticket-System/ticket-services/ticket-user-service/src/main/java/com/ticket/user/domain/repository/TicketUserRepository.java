package com.ticket.user.domain.repository;

import com.ticket.user.domain.model.TicketUser;

import java.util.List;
import java.util.Optional;

/**
 * 购票人仓储。实现负责证件号的 AES-GCM 加解密，领域层拿到的始终是明文模型。
 */
public interface TicketUserRepository {

    Optional<TicketUser> findById(Long id);

    List<TicketUser> listByUserId(Long userId);

    int countByUserId(Long userId);

    void save(TicketUser ticketUser);

    /** 按 id + userId 逻辑删除，返回受影响行数；0 表示不存在或不属于当前用户 */
    int deleteByIdAndUserId(Long id, Long userId);
}
