package com.ticket.ticket.application;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.common.core.api.PageResult;
import com.ticket.common.core.api.ResultCode;
import com.ticket.common.core.exception.BusinessException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.ticket.domain.model.RiskBlacklist;
import com.ticket.ticket.domain.model.RiskDecisionLog;
import com.ticket.ticket.domain.model.RiskDecisionQuery;
import com.ticket.ticket.domain.model.RiskRule;
import com.ticket.ticket.domain.repository.RiskBlacklistRepository;
import com.ticket.ticket.domain.repository.RiskDecisionRepository;
import com.ticket.ticket.domain.repository.RiskRuleRepository;
import com.ticket.ticket.domain.service.HashSupport;
import com.ticket.ticket.domain.service.IdNumberHasher;
import com.ticket.ticket.domain.service.RiskEvaluation;
import com.ticket.ticket.domain.service.RiskRuleEngine;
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
public class RiskAdminService {

    private static final int MAX_PAGE_SIZE = 100;

    private final RiskRuleRepository rules;
    private final RiskBlacklistRepository blacklist;
    private final RiskDecisionRepository decisions;
    private final ObjectMapper objectMapper;
    private final IdNumberHasher idNumberHasher;

    public RiskAdminService(RiskRuleRepository rules, RiskBlacklistRepository blacklist,
                            RiskDecisionRepository decisions, ObjectMapper objectMapper,
                            IdNumberHasher idNumberHasher) {
        this.rules = rules;
        this.blacklist = blacklist;
        this.decisions = decisions;
        this.objectMapper = objectMapper;
        this.idNumberHasher = idNumberHasher;
    }

    public List<RiskRule> listRules() {
        return rules.findAll();
    }

    @Transactional(rollbackFor = Exception.class)
    public RiskRule createRule(RiskRule draft) {
        RiskRule rule = validateRule(draft, null);
        if (rules.existsByRuleCode(rule.ruleCode())) {
            throw new BusinessException(ResultCode.CONFLICT, "规则编码已存在：" + rule.ruleCode());
        }
        RiskRule toSave = new RiskRule(SnowflakeIdGenerator.getInstance().nextId(), rule.ruleCode(),
                rule.ruleName(), rule.ruleType(), rule.paramsJson(), rule.action(), rule.priority(),
                rule.enabled(), rule.description());
        rules.insert(toSave);
        return toSave;
    }

    @Transactional(rollbackFor = Exception.class)
    public RiskRule updateRule(Long id, RiskRule draft) {
        RiskRule existing = rules.findById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "风控规则不存在"));
        RiskRule rule = validateRule(draft, existing);
        if (!existing.ruleCode().equals(rule.ruleCode()) && rules.existsByRuleCode(rule.ruleCode())) {
            throw new BusinessException(ResultCode.CONFLICT, "规则编码已存在：" + rule.ruleCode());
        }
        RiskRule updated = new RiskRule(id, rule.ruleCode(), rule.ruleName(), rule.ruleType(), rule.paramsJson(),
                rule.action(), rule.priority(), rule.enabled(), rule.description());
        rules.update(updated);
        return updated;
    }

    @Transactional(rollbackFor = Exception.class)
    public void setRuleEnabled(Long id, boolean enabled) {
        RiskRule existing = rules.findById(id).
                orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "风控规则不存在"));
        rules.update(new RiskRule(existing.id(), existing.ruleCode(), existing.ruleName(), existing.ruleType(),
                existing.paramsJson(), existing.action(), existing.priority(), enabled, existing.description()));
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteRule(Long id) {
        rules.findById(id).orElseThrow(() -> new BusinessException(ResultCode.NOT_FOUND, "风控规则不存在"));
        rules.deleteById(id);
    }

    public List<RiskBlacklist> listBlacklist() {
        return blacklist.findAll();
    }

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
        blacklist.upsert(new RiskBlacklist(null, type, value, normalizedReason, expireAt, true));
    }

    @Transactional(rollbackFor = Exception.class)
    public void deleteBlacklist(Long id) {
        blacklist.deleteById(id);
    }

    public PageResult<RiskDecisionLog> pageDecisions(RiskDecisionQuery query, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        return decisions.page(query, safePage, safeSize);
    }

    private RiskRule validateRule(RiskRule draft, RiskRule existing) {
        String ruleCode = requireText(draft.ruleCode(), "规则编码不能为空");
        if (ruleCode.length() > 64) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则编码不能超过 64 个字符");
        }
        String ruleName = requireText(draft.ruleName(), "规则名称不能为空");
        if (ruleName.length() > 100) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则名称不能超过 100 个字符");
        }
        String ruleType = requireText(draft.ruleType(), "规则类型不能为空").toUpperCase(Locale.ROOT);
        if (!RiskRuleEngine.SUPPORTED_RULE_TYPES.contains(ruleType)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "不支持的规则类型：" + ruleType);
        }
        String action = requireText(draft.action(), "规则动作不能为空").toUpperCase(Locale.ROOT);
        if (!RiskEvaluation.CHALLENGE.equals(action) && !RiskEvaluation.REJECT.equals(action)) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则动作只允许 CHALLENGE 或 REJECT");
        }
        String paramsJson = requireText(draft.paramsJson(), "规则参数不能为空");
        try {
            JsonNode node = objectMapper.readTree(paramsJson);
            if (node == null || !node.isObject()) {
                throw new BusinessException(ResultCode.PARAM_ERROR, "规则参数必须是 JSON 对象");
            }
        } catch (JsonProcessingException e) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则参数不是合法 JSON");
        }
        int priority = draft.priority() == null ? 100 : draft.priority();
        if (priority < 0) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则优先级不能为负数");
        }
        String description = draft.description() == null ? "" : draft.description().trim();
        if (description.length() > 255) {
            throw new BusinessException(ResultCode.PARAM_ERROR, "规则说明不能超过 255 个字符");
        }
        return new RiskRule(existing == null ? null : existing.id(), ruleCode, ruleName, ruleType, paramsJson.trim(),
                action, priority, draft.enabled() == null ? Boolean.TRUE : draft.enabled(), description);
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
