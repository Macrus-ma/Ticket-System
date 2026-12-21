package com.ticket.trade.service.impl.ticket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.trade.dto.ticket.RiskDecisionQuery;
import com.ticket.trade.entity.ticket.RiskBlacklist;
import com.ticket.trade.entity.ticket.RiskDecisionLog;
import com.ticket.trade.entity.ticket.RiskRule;
import com.ticket.trade.repository.ticket.RiskBlacklistRepository;
import com.ticket.trade.repository.ticket.RiskDecisionRepository;
import com.ticket.trade.repository.ticket.RiskRuleRepository;
import com.ticket.trade.rule.ticket.HashSupport;
import com.ticket.trade.rule.ticket.IdNumberHasher;
import com.ticket.trade.rule.ticket.RiskEvaluation;
import com.ticket.trade.rule.ticket.RiskRuleEngine;
import com.ticket.trade.service.ticket.RiskAdminService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;

/**
 * 风控规则、黑名单与决策审计的管理用例。
 */
@Service
@RequiredArgsConstructor
public class RiskAdminServiceImpl implements RiskAdminService {

    private static final int MAX_PAGE_SIZE = 100;

    private final RiskRuleRepository riskRuleRepository;
    private final RiskBlacklistRepository riskBlacklistRepository;
    private final RiskDecisionRepository riskDecisionRepository;
    private final ObjectMapper objectMapper;
    private final IdNumberHasher idNumberHasher;

    @Override
    public List<RiskRule> listRules() {
        return riskRuleRepository.findAll();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RiskRule createRule(RiskRule draft) {
        RiskRule rule = validateRule(draft, null);
        if (riskRuleRepository.existsByRuleCode(rule.getRuleCode())) {
            throw new BusinessException(ResultCode.CONFLICT, "规则编码已存在：" + rule.getRuleCode());
        }
        RiskRule toSave = RiskRule.builder().
                ruleCode(rule.getRuleCode()).
                ruleName(rule.getRuleName()).
                ruleType(rule.getRuleType()).
                paramsJson(rule.getParamsJson()).
                action(rule.getAction()).
                priority(rule.getPriority()).
                enabled(rule.getEnabled()).
                description(rule.getDescription()).
                build();
        riskRuleRepository.save(toSave);
        return toSave;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public RiskRule updateRule(Long id, RiskRule draft) {
        RiskRule existing = riskRuleRepository.getOptById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "风控规则不存在"));
        RiskRule rule = validateRule(draft, existing);
        if (!existing.getRuleCode().equals(rule.getRuleCode()) && riskRuleRepository.existsByRuleCode(rule.getRuleCode())) {
            throw new BusinessException(ResultCode.CONFLICT, "规则编码已存在：" + rule.getRuleCode());
        }
        RiskRule updated = RiskRule.builder().
                ruleCode(rule.getRuleCode()).
                ruleName(rule.getRuleName()).
                ruleType(rule.getRuleType()).
                paramsJson(rule.getParamsJson()).
                action(rule.getAction()).
                priority(rule.getPriority()).
                enabled(rule.getEnabled()).
                description(rule.getDescription()).
                build();
        updated.setId(id);
        riskRuleRepository.updateById(updated);
        return updated;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void setRuleEnabled(Long id, boolean enabled) {
        RiskRule existing = riskRuleRepository.getOptById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "风控规则不存在"));
        RiskRule updated = existing.toBuilder().enabled(enabled).build();
        updated.setId(id);
        riskRuleRepository.updateById(updated);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteRule(Long id) {
        riskRuleRepository.getOptById(id).orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "风控规则不存在"));
        riskRuleRepository.deleteById(id);
    }

    @Override
    public List<RiskBlacklist> listBlacklist() {
        return riskBlacklistRepository.findAll();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void addBlacklist(String subjectType, String rawSubjectValue, String reason, LocalDateTime expireAt) {
        String type = subjectType == null ? "" : subjectType.trim().toUpperCase(Locale.ROOT);
        String value = normalizeSubjectValue(type, rawSubjectValue);
        if (expireAt != null && !expireAt.isAfter(LocalDateTime.now())) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "黑名单过期时间必须晚于当前时间");
        }
        String normalizedReason = reason == null ? "" : reason.trim();
        if (normalizedReason.length() > 255) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "黑名单原因不能超过 255 个字符");
        }
        riskBlacklistRepository.upsert(RiskBlacklist.builder().
                subjectType(type).
                subjectValue(value).
                reason(normalizedReason).
                expireAt(expireAt).
                enabled(true).
                build());
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteBlacklist(Long id) {
        riskBlacklistRepository.deleteById(id);
    }

    @Override
    public PageResult<RiskDecisionLog> pageDecisions(RiskDecisionQuery query, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return riskDecisionRepository.page(query, safePage, safeSize);
    }

    private RiskRule validateRule(RiskRule draft, RiskRule existing) {
        String ruleCode = requireText(draft.getRuleCode(), "规则编码不能为空");
        if (ruleCode.length() > 64) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则编码不能超过 64 个字符");
        }
        String ruleName = requireText(draft.getRuleName(), "规则名称不能为空");
        if (ruleName.length() > 100) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则名称不能超过 100 个字符");
        }
        String ruleType = requireText(draft.getRuleType(), "规则类型不能为空").toUpperCase(Locale.ROOT);
        if (!RiskRuleEngine.SUPPORTED_RULE_TYPES.contains(ruleType)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的规则类型：" + ruleType);
        }
        String action = requireText(draft.getAction(), "规则动作不能为空").toUpperCase(Locale.ROOT);
        if (!RiskEvaluation.CHALLENGE.equals(action) && !RiskEvaluation.REJECT.equals(action)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则动作只允许 CHALLENGE 或 REJECT");
        }
        String paramsJson = requireText(draft.getParamsJson(), "规则参数不能为空");
        try {
            JsonNode node = objectMapper.readTree(paramsJson);
            if (node == null || !node.isObject()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "规则参数必须是 JSON 对象");
            }
        } catch (JsonProcessingException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则参数不是合法 JSON");
        }
        int priority = draft.getPriority() == null ? 100 : draft.getPriority();
        if (priority < 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则优先级不能为负数");
        }
        String description = draft.getDescription() == null ? "" : draft.getDescription().trim();
        if (description.length() > 255) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则说明不能超过 255 个字符");
        }
        RiskRule validated = RiskRule.builder().
                ruleCode(ruleCode).
                ruleName(ruleName).
                ruleType(ruleType).
                paramsJson(paramsJson.trim()).
                action(action).
                priority(priority).
                enabled(draft.getEnabled() == null ? Boolean.TRUE : draft.getEnabled()).
                description(description).
                build();
        if (existing != null) {
            validated.setId(existing.getId());
        }
        return validated;
    }

    private String normalizeSubjectValue(String subjectType, String rawValue) {
        String value = requireText(rawValue, "黑名单对象不能为空").trim();
        return switch (subjectType) {
            case RiskBlacklist.TYPE_USER -> {
                if (!value.matches("\\d+")) {
                    throw new BusinessException(ResultCode.PARAM_ERROR, "用户黑名单对象必须是用户ID");
                }
                yield value;
            }
            case RiskBlacklist.TYPE_IP -> {
                if (value.length() > 64) {
                    throw new BusinessException(ResultCode.PARAM_ERROR, "IP 长度不能超过 64");
                }
                yield value;
            }
            case RiskBlacklist.TYPE_DEVICE -> HashSupport.sha256Hex(value);
            case RiskBlacklist.TYPE_ID -> idNumberHasher.hash(value);
            default -> throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的黑名单类型：" + subjectType);
        };
    }

    private String requireText(String value, String message) {
        if (!StringUtils.hasText(value)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, message);
        }
        return value.trim();
    }
}
