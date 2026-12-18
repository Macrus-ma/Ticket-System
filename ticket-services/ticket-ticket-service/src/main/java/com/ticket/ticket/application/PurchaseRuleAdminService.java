package com.ticket.ticket.application;

import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.ticket.domain.model.PurchaseRule;
import com.ticket.ticket.domain.repository.PurchaseRuleRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 节目级限购/核销时间窗覆盖的管理用例。
 */
@Service
public class PurchaseRuleAdminService {

    private final PurchaseRuleRepository rules;

    public PurchaseRuleAdminService(PurchaseRuleRepository rules) {
        this.rules = rules;
    }

    public List<PurchaseRule> listOverrides() {
        return rules.findAll();
    }

    @Transactional(rollbackFor = Exception.class)
    public void save(Long programId, PurchaseRule rule) {
        if (programId == null || programId <= 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "节目ID不合法");
        }
        boolean empty = rule.maxPerAccount() == null && rule.maxPerId() == null
                && rule.verifyEarlyMinutes() == null && rule.verifyLateMinutes() == null;
        if (empty) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "至少填写一个覆盖项；如需恢复默认请删除该节目规则");
        }
        validateRange("每账号限购", rule.maxPerAccount(), 1, 6);
        validateRange("每证件限购", rule.maxPerId(), 1, 6);
        validateRange("开演前可核销分钟数", rule.verifyEarlyMinutes(), 0, 1440);
        validateRange("开演后可核销分钟数", rule.verifyLateMinutes(), 0, 1440);
        rules.upsert(new PurchaseRule(programId, rule.maxPerAccount(), rule.maxPerId(),
                rule.verifyEarlyMinutes(), rule.verifyLateMinutes()));
    }

    @Transactional(rollbackFor = Exception.class)
    public void delete(Long programId) {
        rules.deleteByProgramId(programId);
    }

    private void validateRange(String name, Integer value, int min, int max) {
        if (value != null && (value < min || value > max)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, name + "必须在 " + min + "~" + max + " 之间");
        }
    }
}
