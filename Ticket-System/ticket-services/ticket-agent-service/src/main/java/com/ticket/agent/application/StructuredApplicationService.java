package com.ticket.agent.application;

import com.ticket.agent.domain.model.AssistantType;
import com.ticket.agent.infrastructure.ai.AiChatClientProvider;
import com.ticket.agent.infrastructure.ai.AiModelStatus;
import com.ticket.agent.interfaces.dto.IntentResponse;
import com.ticket.agent.interfaces.dto.RecommendResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ResponseEntity;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Set;

/**
 * 结构化输出用例。模型可用时用 ChatClient.entity() 直接得到结构化对象；
 * 模型不可用或返回非法结构时回退到确定性规则，保证接口始终有可用返回。
 */
@Service
public class StructuredApplicationService {

    private static final Logger log = LoggerFactory.getLogger(StructuredApplicationService.class);

    private static final Set<String> ALLOWED_INTENTS =
            Set.of("QUERY_PROGRAM", "BUY_TICKET", "CHECK_ORDER", "REFUND", "CONSULT", "OTHER");

    private static final List<String> CITIES = List.of(
            "北京", "上海", "广州", "深圳", "杭州", "成都", "武汉", "西安", "南京", "重庆",
            "天津", "苏州", "长沙", "郑州", "青岛", "厦门");

    private static final List<String> CATEGORIES = List.of(
            "演唱会", "音乐会", "话剧", "戏剧", "儿童剧", "音乐节", "展览", "脱口秀", "相声",
            "体育", "歌剧", "舞剧", "亲子");

    private static final String INTENT_SYSTEM_PROMPT = """
            你是票务意图识别器。根据用户输入判断主意图，只输出 JSON：
            {"intent":"QUERY_PROGRAM|BUY_TICKET|CHECK_ORDER|REFUND|CONSULT|OTHER","confidence":0.0}
            confidence 取 0~1 之间的小数，无法判断时 intent 用 CONSULT、confidence 用 0.5。
            """;

    private static final String RECOMMEND_SYSTEM_PROMPT = """
            你是票务节目推荐解析器。从用户输入中提取节目关键字、城市、节目类型，只输出 JSON：
            {"keyword":"节目关键字","city":"城市名或空字符串","category":"节目类型或空字符串"}
            城市只能是常见中文城市名；类型只能是演唱会/音乐会/话剧/戏剧/儿童剧/音乐节/展览/脱口秀等常见类型，无法确定填空字符串。
            """;

    private static final int MAX_KEYWORD_LENGTH = 30;

    private final AiModelStatus aiModelStatus;

    private final AiChatClientProvider aiChatClientProvider;

    private final AiTraceRecorder aiTraceRecorder;

    public StructuredApplicationService(AiModelStatus aiModelStatus, AiChatClientProvider aiChatClientProvider,
                                        AiTraceRecorder aiTraceRecorder) {
        this.aiModelStatus = aiModelStatus;
        this.aiChatClientProvider = aiChatClientProvider;
        this.aiTraceRecorder = aiTraceRecorder;
    }

    public IntentResponse recognizeIntent(String text, Long userId, String traceId) {
        long start = System.currentTimeMillis();
        if (aiModelStatus.isAvailable()) {
            try {
                ResponseEntity<ChatResponse, IntentModelResult> response = aiChatClientProvider.getOrNull().prompt()
                        .system(INTENT_SYSTEM_PROMPT)
                        .user(text)
                        .call()
                        .responseEntity(IntentModelResult.class);
                IntentModelResult result = response.entity();
                TokenUsage usage = extractUsage(response.response());
                aiTraceRecorder.record(traceId, "", userId, aiModelStatus.getModelName(), AssistantType.ASSISTANT,
                        usage, System.currentTimeMillis() - start, true, "");
                if (result != null && result.intent() != null) {
                    String intent = normalizeIntent(result.intent());
                    double confidence = clamp(result.confidence() == null ? 0.6D : result.confidence());
                    return new IntentResponse(intent, confidence);
                }
            } catch (Exception e) {
                log.warn("模型意图识别失败，回退规则匹配", e);
                aiTraceRecorder.record(traceId, "", userId, aiModelStatus.getModelName(), AssistantType.ASSISTANT,
                        TokenUsage.EMPTY, System.currentTimeMillis() - start, false, e.getMessage());
            }
        }
        return heuristicIntent(text);
    }

    public RecommendResponse recommend(String text, Long userId, String traceId) {
        RecommendResponse heuristic = heuristicRecommend(text);
        long start = System.currentTimeMillis();
        if (aiModelStatus.isAvailable()) {
            try {
                ResponseEntity<ChatResponse, RecommendModelResult> response = aiChatClientProvider.getOrNull().prompt()
                        .system(RECOMMEND_SYSTEM_PROMPT)
                        .user(text)
                        .call()
                        .responseEntity(RecommendModelResult.class);
                RecommendModelResult result = response.entity();
                TokenUsage usage = extractUsage(response.response());
                aiTraceRecorder.record(traceId, "", userId, aiModelStatus.getModelName(), AssistantType.ASSISTANT,
                        usage, System.currentTimeMillis() - start, true, "");
                if (result != null) {
                    return new RecommendResponse(
                            hasText(result.keyword()) ? result.keyword().trim() : heuristic.keyword(),
                            hasText(result.city()) ? result.city().trim() : heuristic.city(),
                            hasText(result.category()) ? result.category().trim() : heuristic.category());
                }
            } catch (Exception e) {
                log.warn("模型推荐解析失败，回退关键词规则", e);
                aiTraceRecorder.record(traceId, "", userId, aiModelStatus.getModelName(), AssistantType.ASSISTANT,
                        TokenUsage.EMPTY, System.currentTimeMillis() - start, false, e.getMessage());
            }
        }
        return heuristic;
    }

    private IntentResponse heuristicIntent(String text) {
        String normalized = text == null ? "" : text.toLowerCase();
        if (containsAny(normalized, "退票", "退款", "退钱", "取消订单", "退单", "退订")) {
            return new IntentResponse("REFUND", 0.9D);
        }
        if (containsAny(normalized, "我的订单", "订单状态", "查订单", "订单号", "支付状态", "付款了吗", "买到票")) {
            return new IntentResponse("CHECK_ORDER", 0.85D);
        }
        if (containsAny(normalized, "买票", "购票", "订票", "下单", "购买", "抢票", "要买")) {
            return new IntentResponse("BUY_TICKET", 0.88D);
        }
        if (containsAny(normalized, "推荐", "有什么", "哪些", "演出", "节目", "演唱会", "音乐会", "话剧",
                "剧场", "展览", "脱口秀", "门票")) {
            return new IntentResponse("QUERY_PROGRAM", 0.8D);
        }
        return new IntentResponse("CONSULT", 0.5D);
    }

    private RecommendResponse heuristicRecommend(String text) {
        String source = text == null ? "" : text.trim();
        String city = CITIES.stream().filter(source::contains).findFirst().orElse("");
        String category = CATEGORIES.stream().filter(source::contains).findFirst().orElse("");
        String keyword = source;
        if (!city.isEmpty()) {
            keyword = keyword.replace(city, "");
        }
        if (!category.isEmpty()) {
            keyword = keyword.replace(category, "");
        }
        for (String prefix : List.of("我想看", "我想买", "帮我找", "帮我推荐", "推荐一下", "有没有", "想看",
                "找一下", "查询", "搜索", "推荐", "的")) {
            keyword = keyword.replace(prefix, "");
        }
        keyword = keyword.replaceAll("[\\s，。！？、,.!?：:；;]+", " ").trim();
        if (keyword.isBlank()) {
            keyword = source.length() <= MAX_KEYWORD_LENGTH ? source : source.substring(0, MAX_KEYWORD_LENGTH);
        } else if (keyword.length() > MAX_KEYWORD_LENGTH) {
            keyword = keyword.substring(0, MAX_KEYWORD_LENGTH);
        }
        return new RecommendResponse(keyword, city, category);
    }

    private String normalizeIntent(String intent) {
        String value = intent.trim().toUpperCase();
        return ALLOWED_INTENTS.contains(value) ? value : "OTHER";
    }

    private double clamp(Double confidence) {
        double value = confidence == null ? 0.5D : confidence;
        return Math.max(0D, Math.min(1D, value));
    }

    private boolean containsAny(String text, String... keywords) {
        for (String keyword : keywords) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return false;
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private TokenUsage extractUsage(ChatResponse response) {
        if (response == null || response.getMetadata() == null || response.getMetadata().getUsage() == null) {
            return TokenUsage.EMPTY;
        }
        Usage usage = response.getMetadata().getUsage();
        int promptTokens = usage.getPromptTokens() == null ? 0 : usage.getPromptTokens();
        int completionTokens = usage.getCompletionTokens() == null ? 0 : usage.getCompletionTokens();
        int totalTokens = usage.getTotalTokens() == null ? promptTokens + completionTokens : usage.getTotalTokens();
        return new TokenUsage(promptTokens, completionTokens, totalTokens);
    }
}
