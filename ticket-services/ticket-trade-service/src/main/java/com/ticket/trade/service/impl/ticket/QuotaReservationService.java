package com.ticket.trade.service.impl.ticket;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.QuotaHolder;
import com.ticket.trade.entity.ticket.RiskDecisionLog;
import com.ticket.trade.repository.ticket.QuotaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Objects;

/**
 * 限购额度的本地事务边界：计数与占位记录必须同成同败。
 * 事务内不做任何远程调用，避免长事务和外部超时拖住数据库连接。
 */
@Service
@RequiredArgsConstructor
public class QuotaReservationService {

    private final QuotaRepository quotaRepository;
    private final RiskDecisionRecorder riskDecisionRecorder;

    @Transactional(rollbackFor = Exception.class)
    public void reserve(Long userId, int quantity, Long showTimeId, List<QuotaHolder> holders,
                        int maxPerAccount, int maxPerId, RiskDecisionLog riskDecision) {
        if (!quotaRepository.increaseAccountUsage(showTimeId, userId, quantity, maxPerAccount)) {
            throw new BusinessException(ResultCode.TICKET_QUOTA_EXCEEDED,
                    "每账号每场最多购买 " + maxPerAccount + " 张，请调整数量后重试");
        }
        for (QuotaHolder holder : holders) {
            if (!quotaRepository.increaseIdentityUsage(showTimeId, holder.getIdHash(), 1, maxPerId)) {
                throw new BusinessException(ResultCode.TICKET_QUOTA_EXCEEDED,
                        "同一证件每场最多购买 " + maxPerId + " 张，请更换观演人");
            }
        }
        for (QuotaHolder holder : holders) {
            quotaRepository.save(holder);
        }
        // 成功路径与额度占位同事务提交；重复订单在占位唯一键处回滚，不额外写审计。
        if (riskDecision != null) {
            riskDecisionRecorder.insert(riskDecision);
        }
    }

    /**
     * 释放尚未支付（HELD）的占位。CONFIRMED 已出票，只能走退票释放，不能被关单/补偿误释放。
     */
    @Transactional(rollbackFor = Exception.class)
    public void releaseHeld(String orderNumber) {
        List<QuotaHolder> holders = quotaRepository.findByOrderNumber(orderNumber);
        for (QuotaHolder holder : holders) {
            if (holder.getState() != QuotaHolder.STATE_HELD) {
                continue;
            }
            if (quotaRepository.transitionState(holder.getId(), QuotaHolder.STATE_HELD, QuotaHolder.STATE_RELEASED)) {
                quotaRepository.decreaseAccountUsage(holder.getShowTimeId(), holder.getUserId(), 1);
                quotaRepository.decreaseIdentityUsage(holder.getShowTimeId(), holder.getIdHash(), 1);
            }
        }
    }

    /**
     * 按票退票成功后释放该票对应的已确认额度；同一张票重复调用只会释放一次。
     * 补票 Ticket 可能没有 admission 占位，找不到时静默跳过。
     */
    @Transactional(rollbackFor = Exception.class)
    public void releaseConfirmed(String orderNumber, Long ticketUserId) {
        for (QuotaHolder holder : quotaRepository.findByOrderNumber(orderNumber)) {
            if (!Objects.equals(holder.getTicketUserId(), ticketUserId)
                    || holder.getState() != QuotaHolder.STATE_CONFIRMED) {
                continue;
            }
            if (quotaRepository.transitionState(holder.getId(), QuotaHolder.STATE_CONFIRMED,
                    QuotaHolder.STATE_RELEASED)) {
                quotaRepository.decreaseAccountUsage(holder.getShowTimeId(), holder.getUserId(), 1);
                if (holder.getIdHash() != null) {
                    quotaRepository.decreaseIdentityUsage(holder.getShowTimeId(), holder.getIdHash(), 1);
                }
            }
        }
    }

    /**
     * 改签前检查目标场次额度：账号与证件在该场次仍有余量才能迁入；
     * 无 admission 占位（历史补票）无需迁移，直接放行。
     */
    public void checkChangeQuota(String orderNumber, Long ticketUserId, Long toShowTimeId,
                                 int maxPerAccount, int maxPerId) {
        QuotaHolder holder = findConfirmedHolder(orderNumber, ticketUserId);
        if (holder == null || holder.getShowTimeId().equals(toShowTimeId)) {
            return;
        }
        if (quotaRepository.accountUsage(toShowTimeId, holder.getUserId()) + 1 > maxPerAccount) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "目标场次超出每账号限购数量，无法改签");
        }
        if (holder.getIdHash() != null
                && quotaRepository.identityUsage(toShowTimeId, holder.getIdHash()) + 1 > maxPerId) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED,
                    "该证件在目标场次已有门票，无法改签");
        }
    }

    /**
     * 改签成功后迁移额度：扣减原场次计数、计入目标场次（带上下限），并把占位迁移到目标场次。
     * 整个本地事务失败会回滚；已迁移过的重复调用直接返回，便于改签补偿重试。
     */
    @Transactional(rollbackFor = Exception.class)
    public void migrateForChange(String orderNumber, Long ticketUserId, Long fromShowTimeId, Long toShowTimeId,
                                 int maxPerAccount, int maxPerId) {
        QuotaHolder holder = findConfirmedHolder(orderNumber, ticketUserId);
        if (holder == null || holder.getShowTimeId().equals(toShowTimeId)) {
            return;
        }
        if (!holder.getShowTimeId().equals(fromShowTimeId)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "电子票额度已发生变化，无法改签");
        }
        quotaRepository.decreaseAccountUsage(fromShowTimeId, holder.getUserId(), 1);
        if (holder.getIdHash() != null) {
            quotaRepository.decreaseIdentityUsage(fromShowTimeId, holder.getIdHash(), 1);
        }
        if (!quotaRepository.increaseAccountUsage(toShowTimeId, holder.getUserId(), 1, maxPerAccount)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "目标场次超出每账号限购数量，无法改签");
        }
        if (holder.getIdHash() != null
                && !quotaRepository.increaseIdentityUsage(toShowTimeId, holder.getIdHash(), 1, maxPerId)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "该证件在目标场次已有门票，无法改签");
        }
        if (!quotaRepository.migrateHolderShowTime(holder.getId(), fromShowTimeId, toShowTimeId)) {
            throw new BusinessException(ResultCode.TICKET_CHANGE_NOT_ALLOWED, "额度迁移失败，请重试");
        }
    }

    private QuotaHolder findConfirmedHolder(String orderNumber, Long ticketUserId) {
        for (QuotaHolder holder : quotaRepository.findByOrderNumber(orderNumber)) {
            if (Objects.equals(holder.getTicketUserId(), ticketUserId)
                    && holder.getState() == QuotaHolder.STATE_CONFIRMED) {
                return holder;
            }
        }
        return null;
    }
}
