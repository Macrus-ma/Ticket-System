package com.ticket.agent.infrastructure.rag.rerank;

import java.nio.file.Path;

/**
 * ONNX cross-encoder 的加载配置。
 *
 * @param modelPath     ONNX 模型文件路径
 * @param tokenizerPath HuggingFace {@code tokenizer.json} 路径
 * @param maxLength     query 与 document 拼接后的最大 token 数
 * @param threadCount   ONNX Runtime 单次推理使用的线程数
 */
public record OnnxCrossEncoderSettings(Path modelPath, Path tokenizerPath, int maxLength, int threadCount) {

    /** 训练时使用的最大序列长度，与 tokenizer_config.json 的 model_max_length 一致 */
    public static final int DEFAULT_MAX_LENGTH = 512;

    public OnnxCrossEncoderSettings {
        if (modelPath == null) {
            throw new IllegalArgumentException("modelPath 不能为空");
        }
        if (tokenizerPath == null) {
            throw new IllegalArgumentException("tokenizerPath 不能为空");
        }
        // 成对编码至少需要 4 个特殊标记（<s> query </s></s> document </s>），再短就没有实际内容了
        if (maxLength < 4) {
            throw new IllegalArgumentException("maxLength 必须不小于 4，当前: " + maxLength);
        }
        if (threadCount < 1) {
            throw new IllegalArgumentException("threadCount 必须不小于 1，当前: " + threadCount);
        }
    }
}
