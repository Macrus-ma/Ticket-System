package com.ticket.agent.application;

import com.ticket.agent.domain.model.ChatMessage;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 多轮查询改写（纯逻辑，无 IO、无模型调用）。
 * <p>
 * 要解决的问题：RAG 只看当前这一句，而多轮对话里用户常问「那手续费呢」「多少钱」，
 * 单句里没有任何可检索的实体，关键词/向量都召回不到正确规则。
 * 这里用规则把上一轮用户问题里的实词补进来，属于“零成本、可解释”的改写：
 * 改错最多是检索噪声，不改则一定召回不到。
 * </p>
 * <p>
 * 只在两种信号出现时改写：当前问题过短（&lt;8 字），或含指代词/省略问法；
 * 其余情况原样返回，避免把已有上下文的长问题改坏。
 * </p>
 */
@Component
public class QueryRewriter {

    /** 少于这个长度通常无法独立成问，需要上一轮上下文补全 */
    private static final int MIN_STANDALONE_LENGTH = 8;

    /** 改写后最多保留的字数：再长会稀释关键词权重，也会让 BM25 噪声变大 */
    private static final int MAX_REWRITTEN_LENGTH = 60;

    /** 指代词/省略问法：出现任意一个就认为当前问题依赖上下文 */
    private static final List<String> REFERENCE_WORDS = List.of(
            "这个", "那个", "这些", "那些", "它", "上述", "刚才", "上面说的", "前面说的",
            "还有呢", "多少钱", "怎么办", "怎么弄", "如何办", "可以吗", "行不行", "是不是", "然后呢");

    /**
     * 停用词：从上一轮问题里抽关键词时，这些词不携带检索价值。
     * 按“分隔符”处理（替换成空格）而不是直接删除，是为了避免把相邻实词粘成一个不存在的长词。
     */
    private static final List<String> STOP_WORDS = List.of(
            "请问一下", "麻烦问一下", "我想问一下", "想问一下", "请问", "麻烦", "帮我", "我想", "想问",
            "为什么", "怎么样", "怎么", "如何", "多少", "多久", "多长时间", "什么", "哪些", "哪个", "哪里", "哪儿",
            "是否", "能不能", "可以吗", "是不是", "有没有", "还有呢", "还有", "以及",
            "这个", "那个", "这些", "那些", "上述", "刚才", "上面", "前面",
            "我们", "你们", "它们", "他们", "需要", "应该", "可以", "一下",
            "吗", "呢", "吧", "啊", "呀", "的", "了", "我", "你", "他", "她", "它");

    private static final List<String> SORTED_STOP_WORDS = STOP_WORDS.stream().
            // 长词先替换，否则「为什么」会被「什么」拆坏
            sorted(Comparator.comparingInt(String::length).reversed()).
            toList();

    private static final int MIN_KEYWORD_LENGTH = 2;

    /**
     * 改写下当前问题。
     *
     * @param currentQuestion 用户本轮问题
     * @param history         本轮之前的历史消息（时间正序，允许包含 assistant 消息）
     * @return 改写后的查询；不需要改写时返回原问题（已 trim）
     */
    public String rewrite(String currentQuestion, List<ChatMessage> history) {
        String current = currentQuestion == null ? "" : currentQuestion.trim();
        if (current.isEmpty() || history == null || history.isEmpty()) {
            return current;
        }
        if (current.length() >= MAX_REWRITTEN_LENGTH) {
            // 已经很长，本身大概率带足信息，继续拼接只会引入噪声
            return current;
        }
        boolean needsContext = current.length() < MIN_STANDALONE_LENGTH || containsReferenceWord(current);
        if (!needsContext) {
            return current;
        }
        String previousQuestion = lastUserQuestion(history);
        if (previousQuestion.isBlank()) {
            return current;
        }
        String keywords = extractKeywords(previousQuestion, current);
        if (keywords.isBlank()) {
            return current;
        }
        String rewritten = current + " " + keywords;
        return rewritten.length() <= MAX_REWRITTEN_LENGTH
                ? rewritten : rewritten.substring(0, MAX_REWRITTEN_LENGTH);
    }

    /** 取最近一条 user 消息：assistant 的复述可能夹带模板话术，不如用户自己的用词可靠 */
    private String lastUserQuestion(List<ChatMessage> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            ChatMessage message = history.get(i);
            if (message != null && "user".equals(message.role()) && message.content() != null) {
                return message.content().trim();
            }
        }
        return "";
    }

    private boolean containsReferenceWord(String question) {
        String normalized = question.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return REFERENCE_WORDS.stream().anyMatch(normalized::contains);
    }

    /**
     * 抽取上一轮问题的实词。做法：先把停用词替换成空格，再按非中英文/数字字符切分，
     * 保留长度 ≥2 的片段，最后去掉当前问题里已经出现过的词（避免同一句话重复两遍）。
     */
    private String extractKeywords(String previousQuestion, String currentQuestion) {
        String remaining = previousQuestion.replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        for (String stopWord : SORTED_STOP_WORDS) {
            remaining = remaining.replace(stopWord, " ");
        }
        String currentNormalized = currentQuestion.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        Set<String> seen = new HashSet<>();
        List<String> keywords = new ArrayList<>();
        for (String token : remaining.split("[^\\p{IsHan}a-z0-9]+")) {
            if (token.length() < MIN_KEYWORD_LENGTH) {
                continue;
            }
            // 当前问题已包含该词时不再追加，否则改写结果会重复占位
            if (currentNormalized.contains(token)) {
                continue;
            }
            if (seen.add(token)) {
                keywords.add(token);
            }
        }
        return String.join(" ", keywords);
    }
}
