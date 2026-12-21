package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.RiskBlacklist;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 风控黑名单仓储。
 */
public interface RiskBlacklistRepository extends IService<RiskBlacklist> {

    Optional<RiskBlacklist> findActive(String subjectType, String subjectValue, LocalDateTime now);

    /** 一次查询多个主体，按传入顺序返回第一个命中项，避免每个风控主体各打一次数据库。 */
    Optional<RiskBlacklist> findActive(List<Subject> subjects, LocalDateTime now);

    List<RiskBlacklist> findAll();

    /** 按 subjectType + subjectValue 幂等写入，已存在时更新原因、过期时间并重新启用 */
    void upsert(RiskBlacklist blacklist);

    void deleteById(Long id);

    record Subject(String type, String value) {
    }
}
