package com.ticket.ticket.domain.repository;

import com.ticket.ticket.domain.model.RiskBlacklist;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 风控黑名单仓储。
 */
public interface RiskBlacklistRepository {

    Optional<RiskBlacklist> findActive(String subjectType, String subjectValue, LocalDateTime now);

    List<RiskBlacklist> findAll();

    /** 按 subjectType + subjectValue 幂等写入，已存在时更新原因、过期时间并重新启用 */
    void upsert(RiskBlacklist blacklist);

    void deleteById(Long id);
}
