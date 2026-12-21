package com.ticket.trade.service.impl.ticket;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.entity.ticket.PurchaseRule;
import com.ticket.trade.repository.ticket.PurchaseRuleRepository;
import com.ticket.trade.service.ticket.PurchaseRuleAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 节目级限购/核销时间窗覆盖的管理用例。
 */
@Service
@RequiredArgsConstructor
public class PurchaseRuleAdminServiceImpl implements PurchaseRuleAdminService {

    private final PurchaseRuleRepository purchaseRuleRepository;

    @Override
    public List<PurchaseRule> listOverrides() {
        return purchaseRuleRepository.findAll();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void save(Long programId, PurchaseRule rule) {
        if (programId == null || programId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "节目ID不合法");
        }
        boolean empty = rule.getMaxPerAccount() == null && rule.getMaxPerId() == null
                && rule.getVerifyEarlyMinutes() == null && rule.getVerifyLateMinutes() == null;
        if (empty) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "至少填写一个覆盖项；如需恢复默认请删除该节目规则");
        }
        validateRange("每账号限购", rule.getMaxPerAccount(), 1, 6);
        validateRange("每证件限购", rule.getMaxPerId(), 1, 6);
        validateRange("开演前可核销分钟数", rule.getVerifyEarlyMinutes(), 0, 1440);
        validateRange("开演后可核销分钟数", rule.getVerifyLateMinutes(), 0, 1440);
        purchaseRuleRepository.upsert(PurchaseRule.builder().
                programId(programId).
                maxPerAccount(rule.getMaxPerAccount()).
                maxPerId(rule.getMaxPerId()).
                verifyEarlyMinutes(rule.getVerifyEarlyMinutes()).
                verifyLateMinutes(rule.getVerifyLateMinutes()).
                build());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void delete(Long programId) {
        purchaseRuleRepository.deleteByProgramId(programId);
    }

    private void validateRange(String name, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, name + "必须在 " + min + "~" + max + " 之间");
        }
    }
}
