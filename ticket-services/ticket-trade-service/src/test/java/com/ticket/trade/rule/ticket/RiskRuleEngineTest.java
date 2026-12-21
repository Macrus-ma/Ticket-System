package com.ticket.trade.rule.ticket;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.trade.entity.ticket.RiskRule;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RiskRuleEngineTest {

    private final RiskRuleEngine engine = new RiskRuleEngine(new ObjectMapper());

    @Test
    @DisplayName("没有规则命中时放行且没有命中明细")
    void allowsWhenNoRuleHits() {
        RiskEvaluation result = engine.evaluate(List.of(), facts(4, 30, null), facts(0, 1, 1));

        assertThat(result.decision()).isEqualTo(RiskEvaluation.ALLOW);
        assertThat(result.hits()).isEmpty();
    }

    @Test
    @DisplayName("新账号大额下单命中挑战规则")
    void newAccountLargeQuantityChallenges() {
        RiskRule rule = rule("NEW_ACCOUNT_LARGE_QUANTITY", """
                {"accountAgeDays":7,"minQuantity":4}""", "CHALLENGE", 100, true);

        RiskEvaluation result = engine.evaluate(List.of(rule), facts(4, 3, null), facts(0, 1, 1));

        assertThat(result.decision()).isEqualTo(RiskEvaluation.CHALLENGE);
        assertThat(result.hits()).extracting(RiskHit::ruleCode).containsExactly("NEW_ACCOUNT_LARGE_QUANTITY");
    }

    @Test
    @DisplayName("老账号或未达到数量阈值的订单不命中新账号规则")
    void newAccountRuleRespectsAgeAndQuantity() {
        RiskRule rule = rule("NEW_ACCOUNT_LARGE_QUANTITY", """
                {"accountAgeDays":7,"minQuantity":4}""", "CHALLENGE", 100, true);

        assertThat(engine.evaluate(List.of(rule), facts(4, 7, null), facts(0, 1, 1)).decision()).
                isEqualTo(RiskEvaluation.ALLOW);
        assertThat(engine.evaluate(List.of(rule), facts(3, 1, null), facts(0, 1, 1)).decision()).
                isEqualTo(RiskEvaluation.ALLOW);
        assertThat(engine.evaluate(List.of(rule), facts(4, null, null), facts(0, 1, 1)).decision()).
                isEqualTo(RiskEvaluation.ALLOW);
    }

    @Test
    @DisplayName("同 IP 下单次数超过阈值才要求验证码")
    void ipVelocityUsesStrictGreaterThan() {
        RiskRule rule = rule("IP_ORDER_VELOCITY", """
                {"windowMinutes":10,"maxAttempts":20}""", "CHALLENGE", 110, true);

        assertThat(engine.evaluate(List.of(rule), facts(1, 30, null), facts(20, 1, 1)).decision()).
                isEqualTo(RiskEvaluation.ALLOW);
        RiskEvaluation result = engine.evaluate(List.of(rule), facts(1, 30, null), facts(21, 1, 1));
        assertThat(result.decision()).isEqualTo(RiskEvaluation.CHALLENGE);
        assertThat(result.hits().getFirst().description()).contains("21");
    }

    @Test
    @DisplayName("设备或证件关联账号达到阈值直接拒绝")
    void deviceAndIdentityThresholdsReject() {
        RiskRule deviceRule = rule("DEVICE_ACCOUNT_COUNT", """
                {"windowHours":24,"maxAccounts":5}""", "REJECT", 120, true);
        RiskRule idRule = rule("ID_ACCOUNT_COUNT", """
                {"windowHours":24,"maxAccounts":3}""", "REJECT", 130, true);

        assertThat(engine.evaluate(List.of(deviceRule), facts(1, 30, List.of("h1")), facts(0, 5, 1)).decision()).
                isEqualTo(RiskEvaluation.REJECT);
        assertThat(engine.evaluate(List.of(idRule), facts(1, 30, List.of("h1")), facts(0, 1, 3)).decision()).
                isEqualTo(RiskEvaluation.REJECT);
        assertThat(engine.evaluate(List.of(deviceRule), facts(1, 30, List.of("h1")), facts(0, 4, 1)).decision()).
                isEqualTo(RiskEvaluation.ALLOW);
    }

    @Test
    @DisplayName("拒绝优先级高于挑战并保留全部命中明细")
    void rejectOutranksChallenge() {
        RiskRule challenge = rule("IP_ORDER_VELOCITY", """
                {"windowMinutes":10,"maxAttempts":20}""", "CHALLENGE", 100, true);
        RiskRule reject = rule("DEVICE_ACCOUNT_COUNT", """
                {"windowHours":24,"maxAccounts":5}""", "REJECT", 110, true);

        RiskEvaluation result = engine.evaluate(List.of(challenge, reject), facts(1, 30, List.of("h1")),
                facts(21, 5, 1));

        assertThat(result.decision()).isEqualTo(RiskEvaluation.REJECT);
        assertThat(result.hits()).hasSize(2);
    }

    @Test
    @DisplayName("黑名单直接拒绝且不依赖规则配置")
    void blacklistRejects() {
        RiskEvaluation result = engine.evaluate(List.of(), facts(1, 30, null, "黄牛账号"), facts(0, 1, 1));

        assertThat(result.decision()).isEqualTo(RiskEvaluation.REJECT);
        assertThat(result.hits()).extracting(RiskHit::ruleCode).containsExactly("BLACKLIST");
    }

    @Test
    @DisplayName("停用或参数非法的规则被跳过，不影响其他规则")
    void skipsDisabledAndInvalidRules() {
        RiskRule disabled = rule("IP_ORDER_VELOCITY", "{}", "REJECT", 100, false);
        RiskRule invalidJson = rule("IP_ORDER_VELOCITY", "not-json", "REJECT", 101, true);
        RiskRule unknownType = RiskRule.builder().
                ruleCode("UNKNOWN").
                ruleName("未知规则").
                ruleType("UNKNOWN_TYPE").
                paramsJson("{}").
                action("REJECT").
                priority(102).
                enabled(true).
                description("").
                build();
        unknownType.setId(1L);
        RiskRule valid = rule("NEW_ACCOUNT_LARGE_QUANTITY", """
                {"accountAgeDays":7,"minQuantity":4}""", "CHALLENGE", 103, true);

        RiskEvaluation result = engine.evaluate(List.of(disabled, invalidJson, unknownType, valid),
                facts(4, 1, null), facts(999, 999, 999));

        assertThat(result.decision()).isEqualTo(RiskEvaluation.CHALLENGE);
        assertThat(result.hits()).extracting(RiskHit::ruleCode).containsExactly("NEW_ACCOUNT_LARGE_QUANTITY");
    }

    private RiskRule rule(String type, String params, String action, int priority, boolean enabled) {
        RiskRule rule = RiskRule.builder().
                ruleCode(type).
                ruleName(type).
                ruleType(type).
                paramsJson(params).
                action(action).
                priority(priority).
                enabled(enabled).
                description("").
                build();
        rule.setId(1L);
        return rule;
    }

    private RiskFacts facts(int quantity, Integer accountAgeDays, List<String> idHashes) {
        return facts(quantity, accountAgeDays, idHashes, null);
    }

    private RiskFacts facts(int quantity, Integer accountAgeDays, List<String> idHashes, String blacklistReason) {
        return new RiskFacts(quantity, accountAgeDays, idHashes == null ? List.of() : idHashes, blacklistReason);
    }

    private RiskFactSource facts(int ipAttempts, int deviceAccounts, int idAccounts) {
        return new RiskFactSource() {
            @Override
            public int ipAttempts(int windowMinutes) {
                return ipAttempts;
            }

            @Override
            public int deviceAccounts(int windowHours) {
                return deviceAccounts;
            }

            @Override
            public int idAccounts(List<String> idHashes, int windowHours) {
                return idAccounts;
            }
        };
    }
}
