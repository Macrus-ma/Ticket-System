package com.ticket.agent.domain.repository;

import com.ticket.agent.domain.model.AiFeedback;

import java.util.List;

/**
 * 用户反馈仓储。个人列表按用户归属读取，导出候选时管理员可读取全量最近反馈。
 */
public interface AiFeedbackRepository {

    void save(AiFeedback feedback);

    List<AiFeedback> listByUser(Long userId, int limit);

    List<AiFeedback> listLatest(int limit);
}
