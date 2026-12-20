package com.ticket.agent.infrastructure.rag.rerank;

/**
 * cross-encoder 加载或推理失败。
 * <p>
 * 这是运行时异常：跨编码器是召回后的增强能力，上层捕获后回退到原排序即可，
 * 不需要在调用链每一层显式声明。
 * </p>
 */
public class CrossEncoderException extends RuntimeException {

    public CrossEncoderException(String message) {
        super(message);
    }

    public CrossEncoderException(String message, Throwable cause) {
        super(message, cause);
    }
}
