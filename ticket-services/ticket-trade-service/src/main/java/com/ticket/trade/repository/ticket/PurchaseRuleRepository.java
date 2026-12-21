package com.ticket.trade.repository.ticket;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ticket.trade.entity.ticket.PurchaseRule;

import java.util.List;
import java.util.Optional;

/**
 * 节目级购票/核销规则覆盖仓储。
 */
public interface PurchaseRuleRepository extends IService<PurchaseRule> {

    Optional<PurchaseRule> findByProgramId(Long programId);

    List<PurchaseRule> findAll();

    void upsert(PurchaseRule rule);

    void deleteByProgramId(Long programId);
}
