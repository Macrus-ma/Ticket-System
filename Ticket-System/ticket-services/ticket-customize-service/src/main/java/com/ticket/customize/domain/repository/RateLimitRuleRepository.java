package com.ticket.customize.domain.repository;

import com.ticket.customize.domain.model.RateLimitRule;

import java.util.List;
import java.util.Optional;

/**
 * 限流规则仓储。应用层只依赖本接口，PO / MyBatis-Plus 细节留在基础设施层。
 */
public interface RateLimitRuleRepository {

    /** 全部规则（含停用），按 priority 升序返回，供管理端列表展示 */
    List<RateLimitRule> findAll();

    /** 只返回启用规则；Redis 全量重建只写这一批，停用规则不进入网关 */
    List<RateLimitRule> findEnabled();

    Optional<RateLimitRule> findById(Long id);

    /** 用于新增/改名前的重名校验，给管理端返回可读提示，而不是直接抛数据库唯一键异常 */
    Optional<RateLimitRule> findByName(String name);

    void insert(RateLimitRule rule);

    void update(RateLimitRule rule);

    /** 启停只改 enabled 字段，返回是否命中记录 */
    boolean updateEnabled(Long id, boolean enabled);

    /** 逻辑删除，返回是否命中记录 */
    boolean deleteById(Long id);
}
