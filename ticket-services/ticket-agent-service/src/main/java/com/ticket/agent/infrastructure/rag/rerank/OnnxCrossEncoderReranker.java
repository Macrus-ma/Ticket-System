package com.ticket.agent.infrastructure.rag.rerank;

import ai.djl.huggingface.tokenizers.Encoding;
import ai.djl.huggingface.tokenizers.HuggingFaceTokenizer;
import ai.djl.util.PairList;
import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OnnxValue;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import ai.onnxruntime.TensorInfo;

import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 基于 ONNX Runtime 与 HuggingFace tokenizer 的本地 cross-encoder 实现。
 * <p>
 * 模型输入输出在构造时从 ONNX 会话探测：只喂给模型实际声明的输入
 * （{@code input_ids}、{@code attention_mask}，存在时再加 {@code token_type_ids}），
 * 并读取名为 {@code logits} 的输出，避免把 XLM-R 这类没有 token_type_ids 的模型喂错。
 * 推理过程不持有可变共享状态，可被多线程同时调用；{@link #close()} 后拒绝继续打分。
 * </p>
 */
public final class OnnxCrossEncoderReranker implements CrossEncoderReranker, AutoCloseable {

    private static final String INPUT_IDS = "input_ids";

    private static final String ATTENTION_MASK = "attention_mask";

    private static final String TOKEN_TYPE_IDS = "token_type_ids";

    private static final String LOGITS = "logits";

    private static final Set<String> SUPPORTED_INPUTS = Set.of(INPUT_IDS, ATTENTION_MASK, TOKEN_TYPE_IDS);

    private final OrtEnvironment environment;

    private final OrtSession session;

    private final HuggingFaceTokenizer tokenizer;

    private final ModelSignature signature;

    private final String modelPath;

    private final Object tokenizerLock = new Object();

    private final AtomicBoolean closed = new AtomicBoolean();

    /**
     * 使用默认 {@code maxLength=512} 与单线程推理构造。
     *
     * @param modelPath     ONNX 模型文件路径
     * @param tokenizerPath HuggingFace {@code tokenizer.json} 路径
     */
    public OnnxCrossEncoderReranker(Path modelPath, Path tokenizerPath) {
        this(new OnnxCrossEncoderSettings(modelPath, tokenizerPath,
                OnnxCrossEncoderSettings.DEFAULT_MAX_LENGTH, 1));
    }

    /**
     * 加载模型与 tokenizer。文件缺失、模型签名不支持或依赖原生库加载失败时立即抛出异常。
     *
     * @param settings 模型、tokenizer、最大长度与线程数配置
     * @throws CrossEncoderException 模型或 tokenizer 无法加载
     */
    public OnnxCrossEncoderReranker(OnnxCrossEncoderSettings settings) {
        Objects.requireNonNull(settings, "settings 不能为空");
        requireReadableFile(settings.modelPath(), "模型文件");
        requireReadableFile(settings.tokenizerPath(), "tokenizer 文件");
        this.environment = OrtEnvironment.getEnvironment();
        this.modelPath = settings.modelPath().toString();
        LoadedModel loaded = load(settings);
        this.session = loaded.session();
        this.tokenizer = loaded.tokenizer();
        this.signature = loaded.signature();
    }

    @Override
    public float score(String query, String document) {
        return scoreBatch(query, List.of(requireText(document, "document")))[0];
    }

    @Override
    public float[] scoreBatch(String query, List<String> documents) {
        requireText(query, "query");
        Objects.requireNonNull(documents, "documents 不能为空");
        if (closed.get()) {
            throw new CrossEncoderException("reranker 已关闭，无法继续打分: model=" + modelPath);
        }
        if (documents.isEmpty()) {
            return new float[0];
        }
        List<String> checkedDocuments = new ArrayList<>(documents.size());
        for (String document : documents) {
            checkedDocuments.add(requireText(document, "documents 元素"));
        }
        return infer(encode(query, checkedDocuments));
    }

    /**
     * 释放 ONNX 会话与 tokenizer 原生资源；重复调用无副作用。
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            tokenizer.close();
        } finally {
            try {
                session.close();
            } catch (OrtException e) {
                throw new CrossEncoderException("关闭 reranker 会话失败: model=" + modelPath, e);
            }
        }
    }

    private LoadedModel load(OnnxCrossEncoderSettings settings) {
        OrtSession.SessionOptions options = new OrtSession.SessionOptions();
        OrtSession createdSession = null;
        HuggingFaceTokenizer createdTokenizer = null;
        try {
            options.setIntraOpNumThreads(settings.threadCount());
            options.setInterOpNumThreads(1);
            options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
            createdSession = environment.createSession(settings.modelPath().toString(), options);
            ModelSignature modelSignature = probeSignature(createdSession, settings.modelPath());
            createdTokenizer = createTokenizer(settings);
            return new LoadedModel(createdSession, createdTokenizer, modelSignature);
        } catch (IOException | OrtException e) {
            closeAfterFailure(createdTokenizer, e);
            closeAfterFailure(createdSession, e);
            throw new CrossEncoderException("加载 cross-encoder 失败: model=" + settings.modelPath()
                    + ", tokenizer=" + settings.tokenizerPath() + "，原因: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            closeAfterFailure(createdTokenizer, e);
            closeAfterFailure(createdSession, e);
            throw e;
        } finally {
            options.close();
        }
    }

    /**
     * 探测模型真实签名：只接受可映射到当前预处理的输入名，输出必须是 logits。
     */
    private static ModelSignature probeSignature(OrtSession session, Path modelPath) throws OrtException {
        Set<String> inputNames = session.getInputNames();
        if (!inputNames.contains(INPUT_IDS) || !inputNames.contains(ATTENTION_MASK)) {
            throw new CrossEncoderException("模型缺少必需输入 input_ids/attention_mask，实际输入: "
                    + inputNames + "，model=" + modelPath);
        }
        List<String> unsupportedInputs = inputNames.stream()
                .filter(name -> !SUPPORTED_INPUTS.contains(name))
                .sorted()
                .toList();
        if (!unsupportedInputs.isEmpty()) {
            throw new CrossEncoderException("模型包含不支持的输入 " + unsupportedInputs
                    + "，当前仅支持 " + SUPPORTED_INPUTS + "，model=" + modelPath);
        }
        if (!session.getOutputNames().contains(LOGITS)) {
            throw new CrossEncoderException("模型输出缺少 logits，实际输出: "
                    + session.getOutputNames() + "，model=" + modelPath);
        }
        return new ModelSignature(inputNames.contains(TOKEN_TYPE_IDS));
    }

    private static HuggingFaceTokenizer createTokenizer(OnnxCrossEncoderSettings settings) throws IOException {
        HuggingFaceTokenizer.Builder builder = HuggingFaceTokenizer.builder()
                .optTokenizerPath(settings.tokenizerPath())
                .optAddSpecialTokens(true)
                .optTruncation(true)
                .optPadding(true)
                .optMaxLength(settings.maxLength());
        // bge-reranker-base 是 XLM-R：tokenizer.json 没写 pad token，而 XLM-R 的 pad id 是 1 不是 0；
        // 同目录的 tokenizer_config.json 给出 <pad>，交给 DJL 解析后批量 padding 才不会污染输入。
        Path tokenizerConfig = settings.tokenizerPath().resolveSibling("tokenizer_config.json");
        if (Files.isRegularFile(tokenizerConfig)) {
            builder.optTokenizerConfigPath(tokenizerConfig.toString());
        }
        return builder.build();
    }

    private Encoding[] encode(String query, List<String> documents) {
        PairList<String, String> pairs = new PairList<>(documents.size());
        for (String document : documents) {
            pairs.add(query, document);
        }
        try {
            // DJL 的 JNI 编码调用共用同一个原生 tokenizer 句柄，这里串行化分词；ONNX 推理本身可并发。
            synchronized (tokenizerLock) {
                return tokenizer.batchEncode(pairs);
            }
        } catch (RuntimeException e) {
            throw new CrossEncoderException("reranker 分词失败: model=" + modelPath
                    + "，原因: " + e.getMessage(), e);
        }
    }

    private float[] infer(Encoding[] encodings) {
        int batchSize = encodings.length;
        int sequenceLength = encodings[0].getIds().length;
        long[] inputIds = new long[batchSize * sequenceLength];
        long[] attentionMask = new long[batchSize * sequenceLength];
        long[] tokenTypeIds = signature.includesTokenTypeIds()
                ? new long[batchSize * sequenceLength] : null;
        for (int i = 0; i < batchSize; i++) {
            Encoding encoding = encodings[i];
            int offset = i * sequenceLength;
            requireEncodingLength(encoding.getIds(), sequenceLength, INPUT_IDS, i);
            requireEncodingLength(encoding.getAttentionMask(), sequenceLength, ATTENTION_MASK, i);
            System.arraycopy(encoding.getIds(), 0, inputIds, offset, sequenceLength);
            System.arraycopy(encoding.getAttentionMask(), 0, attentionMask, offset, sequenceLength);
            if (tokenTypeIds != null) {
                requireEncodingLength(encoding.getTypeIds(), sequenceLength, TOKEN_TYPE_IDS, i);
                System.arraycopy(encoding.getTypeIds(), 0, tokenTypeIds, offset, sequenceLength);
            }
        }
        long[] shape = {batchSize, sequenceLength};
        try (OnnxTensor inputIdsTensor = longTensor(inputIds, shape);
             OnnxTensor attentionMaskTensor = longTensor(attentionMask, shape);
             OnnxTensor tokenTypeIdsTensor = tokenTypeIds == null ? null : longTensor(tokenTypeIds, shape)) {
            Map<String, OnnxTensor> feeds = new HashMap<>(3);
            feeds.put(INPUT_IDS, inputIdsTensor);
            feeds.put(ATTENTION_MASK, attentionMaskTensor);
            if (tokenTypeIdsTensor != null) {
                feeds.put(TOKEN_TYPE_IDS, tokenTypeIdsTensor);
            }
            try (OrtSession.Result result = session.run(feeds, Set.of(LOGITS))) {
                return readLogits(result, batchSize);
            }
        } catch (OrtException e) {
            throw new CrossEncoderException("reranker 推理失败: model=" + modelPath
                    + "，原因: " + e.getMessage(), e);
        }
    }

    private OnnxTensor longTensor(long[] values, long[] shape) throws OrtException {
        return OnnxTensor.createTensor(environment, LongBuffer.wrap(values), shape);
    }

    private static float[] readLogits(OrtSession.Result result, int batchSize) {
        OnnxValue value = result.get(LOGITS)
                .orElseThrow(() -> new CrossEncoderException("reranker 输出缺少 logits"));
        if (!(value instanceof OnnxTensor logitsTensor)) {
            throw new CrossEncoderException("reranker 输出 logits 不是张量: " + value.getType());
        }
        TensorInfo info = logitsTensor.getInfo();
        if (info.type != OnnxJavaType.FLOAT) {
            throw new CrossEncoderException("reranker 输出 logits 类型不是 float32: " + info.type);
        }
        long[] shape = info.getShape();
        long elementCount = 1L;
        for (long dimension : shape) {
            elementCount *= dimension;
        }
        if (shape.length == 0 || shape[0] != batchSize || elementCount != batchSize) {
            throw new CrossEncoderException("reranker 输出 logits 形状应为 [batch, 1]，实际: "
                    + Arrays.toString(shape) + "，batch=" + batchSize);
        }
        float[] scores = new float[batchSize];
        FloatBuffer buffer = logitsTensor.getFloatBuffer().duplicate();
        buffer.rewind();
        buffer.get(scores);
        return scores;
    }

    private static void requireEncodingLength(long[] values, int expected, String name, int index) {
        if (values.length != expected) {
            throw new CrossEncoderException("分词结果长度不一致: " + name + "[" + index + "]="
                    + values.length + "，期望 " + expected);
        }
    }

    private static void requireReadableFile(Path path, String description) {
        if (!Files.isRegularFile(path) || !Files.isReadable(path)) {
            throw new CrossEncoderException(description + "不存在或不可读: " + path);
        }
    }

    private static String requireText(String value, String name) {
        if (value == null) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
        return value;
    }

    private static void closeAfterFailure(AutoCloseable resource, Throwable failure) {
        if (resource == null) {
            return;
        }
        try {
            resource.close();
        } catch (Exception closeError) {
            failure.addSuppressed(closeError);
        }
    }

    private record ModelSignature(boolean includesTokenTypeIds) {
    }

    private record LoadedModel(OrtSession session, HuggingFaceTokenizer tokenizer, ModelSignature signature) {
    }
}
