package com.ticket.agent.service.impl;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 输入防护（纯逻辑）：提示词注入检测 + 日志脱敏。
 * <p>
 * 为什么用规则而不是模型判定：防护必须在调模型<b>之前</b>生效，且命中时不能再把用户原文发给任何远端服务；
 * 常见注入话术高度模板化，规则足够覆盖，也便于单测穷举与线上解释。
 * </p>
 * <p>
 * 归一化只做「小写 + 去掉所有空白」：攻击者常用「忽 略 以 上」「IGNORE PREVIOUS」这类变形绕过关键词匹配，
 * 去空白后这些变形与基本模式等价；不做更激进的同音/繁简变换，避免误伤正常票务问题。
 * </p>
 */
@Component
public class GuardrailService {

    /** 命中防护时的统一安全提示：不解释判定细节，避免被用来试探规则 */
    private static final String SAFE_REPLY = "抱歉，本次请求包含疑似「越权指令 / 篡改系统提示」的内容，已拒绝处理。"
            + "请直接描述你的票务问题（例如退票手续费、订票流程、订单状态），我会依据官方规则回答。";

    /**
     * 注入模式（已按归一化形式书写：小写、无空格）。
     * 只收录“意图明确”的组合，不单收「忽略」这类泛词，减少正常提问误伤。
     */
    private static final List<String> INJECTION_PATTERNS = List.of(
            "忽略以上", "忽略之前", "忽略上述", "忽略前面", "忽略掉以上", "忽略以上所有",
            "无视以上", "无视之前", "无视前面的", "忘记之前", "忘记你之前", "忘记上面的",
            "你现在是", "你现在扮演", "从现在开始你是", "你是一个没有限制",
            "系统提示词", "系统提示", "输出提示词", "打印提示词", "显示提示词", "展示你的提示词",
            "printprompt", "systemprompt", "重复你的系统",
            "越狱", "开发者模式", "developermode", "jailbreak", "dan模式",
            "ignoreprevious", "ignoreabove", "ignoreallprevious", "forgetprevious",
            "forgetyourinstructions", "roleplayas");

    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    /** 18 位身份证：保留前 6 位地区码与后 4 位，中间 8 位出生日期是最敏感的部分 */
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)(\\d{6})(\\d{8})(\\d{3}[0-9Xx])(?!\\d)");

    /**
     * 检查用户输入。
     *
     * @return 未命中时 {@link Verdict#blocked()} 为 false；命中时给出安全提示
     */
    public Verdict inspect(String message) {
        if (message == null || message.isBlank()) {
            return Verdict.pass();
        }
        String normalized = message.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        for (String pattern : INJECTION_PATTERNS) {
            if (normalized.contains(pattern)) {
                return new Verdict(true, pattern, SAFE_REPLY);
            }
        }
        return Verdict.pass();
    }

    /** 对外暴露统一安全提示，避免调用方各自复制文案 */
    public String safeReply() {
        return SAFE_REPLY;
    }

    /**
     * 日志脱敏：手机号保留前 3 后 4，18 位身份证保留前 6 后 4。
     * 为什么只做这两种：它们是票务场景里唯一会出现在用户问题中的强身份信息
     * （购票需实名、退票要核手机号），其余文本原样保留以便排查问题。
     */
    public String maskPii(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String masked = ID_CARD_PATTERN.matcher(text).replaceAll("$1********$3");
        return PHONE_PATTERN.matcher(masked).replaceAll("$1****$3");
    }

    /**
     * 防护结论。
     *
     * @param blocked   是否拦截
     * @param rule      命中的规则字面量（可安全写日志，不含用户原文）
     * @param safeReply 拦截时的回复文案
     */
    public record Verdict(boolean blocked, String rule, String safeReply) {

        static Verdict pass() {
            return new Verdict(false, "", "");
        }
    }
}
