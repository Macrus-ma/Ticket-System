package com.ticket.agent.application.eval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 离线评测集加载器。
 * <p>
 * 数据放在 {@code resources/eval/rag-qa.jsonl}，一行一道题，便于人工 diff 与追加；
 * 加载失败时返回空列表并打日志，管理端接口会得到 0 题报告而不是启动失败——
 * 评测是运维工具，不能因为它写坏了就拖垮聊天主链路。
 * </p>
 */
@Component
public class RagEvalDataset {

    private static final Logger log = LoggerFactory.getLogger(RagEvalDataset.class);

    private static final String RESOURCE_PATH = "eval/rag-qa.jsonl";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final List<RagEvalCase> cases;
    private final String resourcePath;

    public RagEvalDataset() {
        this(RESOURCE_PATH);
    }

    public RagEvalDataset(String resourcePath) {
        this.resourcePath = resourcePath;
        this.cases = load();
    }

    public String resourcePath() {
        return resourcePath;
    }

    public List<RagEvalCase> cases() {
        return cases;
    }

    private List<RagEvalCase> load() {
        ClassPathResource resource = new ClassPathResource(resourcePath);
        if (!resource.exists()) {
            log.warn("评测集不存在：{}", resourcePath);
            return List.of();
        }
        List<RagEvalCase> loaded = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                String trimmed = line.trim();
                // 允许用 # 注释行补充出题说明，空行直接跳过
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                try {
                    loaded.add(OBJECT_MAPPER.readValue(trimmed, RagEvalCase.class));
                } catch (RuntimeException e) {
                    log.warn("评测集第 {} 行解析失败，已跳过：{}", lineNumber, e.getMessage());
                }
            }
        } catch (IOException e) {
            log.warn("评测集读取失败：{}", resourcePath, e);
            return List.of();
        }
        return List.copyOf(loaded);
    }
}
