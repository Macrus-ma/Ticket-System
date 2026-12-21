package com.ticket.trade.rule.ticket;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.trade.entity.ticket.RiskRule;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 纯规则引擎：按优先级逐条求值，REJECT 优先级高于 CHALLENGE。
 * 规则参数错误或类型未知时跳过该规则并告警，避免一条误配置把全部正常下单挡死。
 */
public class RiskRuleEngine {

    private static final Logger log = LoggerFactory.getLogger(RiskRuleEngine.class);

    public static final String TYPE_NEW_ACCOUNT_LARGE_QUANTITY = "NEW_ACCOUNT_LARGE_QUANTITY";
    public static final String TYPE_IP_ORDER_VELOCITY = "IP_ORDER_VELOCITY";
    public static final String TYPE_DEVICE_ACCOUNT_COUNT = "DEVICE_ACCOUNT_COUNT";
    public static final String TYPE_ID_ACCOUNT_COUNT = "ID_ACCOUNT_COUNT";

    public static final List<String> SUPPORTED_RULE_TYPES = List.of(TYPE_NEW_ACCOUNT_LARGE_QUANTITY,
            TYPE_IP_ORDER_VELOCITY, TYPE_DEVICE_ACCOUNT_COUNT, TYPE_ID_ACCOUNT_COUNT);

    private final ObjectMapper objectMapper;

    public RiskRuleEngine(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public RiskEvaluation evaluate(List<RiskRule> rules, RiskFacts facts, RiskFactSource factSource) {
        List<RiskHit> hits = new ArrayList<>();
        if (facts.blacklistReason() != null && !facts.blacklistReason().isBlank()) {
            hits.add(new RiskHit("BLACKLIST", "黑名单", RiskEvaluation.REJECT, facts.blacklistReason()));
        }
        rules.stream().
                filter(rule -> Boolean.TRUE.equals(rule.getEnabled())).
                sorted(Comparator.comparing(rule -> rule.getPriority() == null ? Integer.MAX_VALUE : rule.getPriority())).
                forEach(rule -> evaluateRule(rule, facts, factSource).ifPresent(hits::add));
        String decision = hits.stream().anyMatch(hit -> RiskEvaluation.REJECT.equals(hit.action()))
                ? RiskEvaluation.REJECT
                : hits.stream().anyMatch(hit -> RiskEvaluation.CHALLENGE.equals(hit.action()))
                ? RiskEvaluation.CHALLENGE
                : RiskEvaluation.ALLOW;
        return new RiskEvaluation(decision, List.copyOf(hits));
    }

    private java.util.Optional<RiskHit> evaluateRule(RiskRule rule, RiskFacts facts, RiskFactSource factSource) {
        String action = normalizeAction(rule.getAction());
        if (action == null) {
            log.warn("风控规则动作不合法，已跳过 ruleCode={} action={}", rule.getRuleCode(), rule.getAction());
            return java.util.Optional.empty();
        }
        JsonNode params = parseParams(rule);
        if (params == null) {
            return java.util.Optional.empty();
        }
        boolean matched;
        String detail;
        switch (rule.getRuleType()) {
            case TYPE_NEW_ACCOUNT_LARGE_QUANTITY -> {
                int accountAgeDays = intParam(params, "accountAgeDays", 7);
                int minQuantity = intParam(params, "minQuantity", 4);
                matched = facts.accountAgeDays() != null
                        && facts.accountAgeDays() < accountAgeDays
                        && facts.quantity() >= minQuantity;
                detail = "注册不满 " + accountAgeDays + " 天的账号单笔购买 " + facts.quantity() + " 张";
            }
            case TYPE_IP_ORDER_VELOCITY -> {
                int windowMinutes = intParam(params, "windowMinutes", 10);
                int maxAttempts = intParam(params, "maxAttempts", 20);
                int attempts = factSource.ipAttempts(windowMinutes);
                matched = attempts > maxAttempts;
                detail = "同一 IP " + windowMinutes + " 分钟内下单 " + attempts + " 次";
            }
            case TYPE_DEVICE_ACCOUNT_COUNT -> {
                int windowHours = intParam(params, "windowHours", 24);
                int maxAccounts = intParam(params, "maxAccounts", 5);
                int accounts = factSource.deviceAccounts(windowHours);
                matched = accounts >= maxAccounts;
                detail = "同一设备 " + windowHours + " 小时内关联 " + accounts + " 个账号下单";
            }
            case TYPE_ID_ACCOUNT_COUNT -> {
                int windowHours = intParam(params, "windowHours", 24);
                int maxAccounts = intParam(params, "maxAccounts", 3);
                int accounts = factSource.idAccounts(facts.idHashes(), windowHours);
                matched = accounts >= maxAccounts;
                detail = "同一证件 " + windowHours + " 小时内关联 " + accounts + " 个账号下单";
            }
            default -> {
                log.warn("未知风控规则类型，已跳过 ruleCode={} ruleType={}", rule.getRuleCode(), rule.getRuleType());
                return java.util.Optional.empty();
            }
        }
        if (!matched) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(new RiskHit(rule.getRuleCode(), rule.getRuleName(), action, detail));
    }

    private JsonNode parseParams(RiskRule rule) {
        try {
            JsonNode node = objectMapper.readTree(rule.getParamsJson());
            if (node == null || !node.isObject()) {
                log.warn("风控规则参数不是 JSON 对象，已跳过 ruleCode={}", rule.getRuleCode());
                return null;
            }
            return node;
        } catch (JsonProcessingException e) {
            log.warn("风控规则参数不是合法 JSON，已跳过 ruleCode={}", rule.getRuleCode(), e);
            return null;
        }
    }

    private int intParam(JsonNode params, String name, int defaultValue) {
        JsonNode value = params.get(name);
        return value != null && value.isNumber() ? value.asInt() : defaultValue;
    }

    private String normalizeAction(String action) {
        if (action == null) {
            return null;
        }
        String normalized = action.trim().toUpperCase(Locale.ROOT);
        return RiskEvaluation.CHALLENGE.equals(normalized) || RiskEvaluation.REJECT.equals(normalized)
                ? normalized : null;
    }
}
