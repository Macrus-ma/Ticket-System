# AI 助手评测、拒答门槛与 Agent 回归（当前口径与历史基线）

> 状态：**当前口径为 2026-12-20 最新一轮实跑**。本页顶部（“当前口径”）只列当前主口径；
> 旧 41+5+3、旧 44 题、旧 100 题报告留出集、旧 M3 Agent 报告等均保留在文末
> [历史基线](#五历史基线保留追溯) 章节，只作追溯，不再与当前口径混用。
>
> 当前知识库为 **103 个真实片段**；真实 embedding 为本机 Ollama `qwen3-embedding:0.6b`
> （1024 维）；ES 为 9.4.9 + 内置 `cjk` analyzer；cross-encoder 默认开启（`bge-reranker-base` ONNX）；
> 生成模型与裁判模型均为 `deepseek-chat`。机器可读结果同步在 `docs/eval/`。

### 部署前核对

语义检索默认门槛为 `min-coverage=0.036`、`min-vector-similarity=0.47`。修改调参项时同步更新 Agent 的 `application.yml` 和 `docker/nacos/config/ticket-agent-service.yml`，运行 `AgentConfigurationParityTest`。模型清单和凭据留在应用侧，密钥通过环境注入。

已有环境需先比对 `ticket-system` 组的 `ticket-agent-service.yml`，保留业务定制后单独发布。检查容器内的 `RAG_GUARD_MIN_COVERAGE`、`RAG_GUARD_MIN_VECTOR_SIMILARITY` 和 `RAG_RETRIEVAL_MODE`，显式值会覆盖模板占位符的默认值。更新 Compose 环境后重新创建 Agent 容器。精排模型路径必须在容器内可读，实际加载状态见 `/api/agent/observability/rag`。

## 当前口径（2026-12-20）

### 结论摘要

- **检索主口径**：ES BM25+kNN+CE（cjk analyzer）冻结 100 题 **Recall@3=0.9033、
  FullRecall@3=0.8300、MRR=0.9617、未满分 17 题**；无 ES 回退内存 BM25+kNN+CE 为
  **0.9133 / 0.8400 / 0.9767、未满分 16 题**。ES+CE 比内存+CE 少命中 1 题，原因是候选排序差异与
  ES dense_vector cosine 分数量纲，**不是 cjk analyzer 未生效**（相对旧映射已修复 2 题、无新增漏题）。
- **门槛**：`application.yml` 保持 `minEvidence=1 / minScore=0.25 / minCoverage=0.036 /
  minVector=0.47`，**本轮未改阈值**。ES+cjk+CE 下 146 道可答题 **146/146 通过**、hard 40 门槛拦截
  **7/40**；内存无 CE 146/146、hard 15/40；内存+CE 146/146、hard 16/40。
- **hard 端到端**（真实 DeepSeek chat + judge，41 可答 + 40 hard）：强化裁判与拒答分类词后，
  内存+CE 与 ES+cjk+CE 均 **40/40（100%）拒答**；两条链路可答 41 题均 **幻觉 0、误拒 0**。
  这是单次真实模型运行结果，模型非确定性仍在，不作为“所有场景永远拒答”的保证。
- **Agent**：统一 AGENT 40 题真实模型回归 **40/40 通过**，`toolSelectionAndArgs` 40/40（100%），
  多轮 8/8（100%），tokens 408051；三角色基线 **10/10**（27227 tokens）。
- **默认链路**：ES 可用时为 ES BM25+kNN+CE；无 ES/ES 不可用时回退内存 BM25+kNN+CE；
  CE 默认 `enabled=true`，模型缺失时告警并回退启发式重排。ES 索引映射版本为 `cjk`，索引名带
  `-cjk` 后缀；旧索引不会静默复用，已发布旧版本需调用管理端 reindex。
- **口径边界**：检索门槛拦截数（如 ES 7/40、内存 15/40 或 16/40、阈值扫描中的 13/40）只是
  **检索门槛阶段指标**，不能与端到端拒答率混写；端到端拒答率见下表。

### 检索：冻结 100 题（真实 Ollama，103 片段，k=3）

> 数据集：`src/test/resources/eval/rag-holdout-frozen.jsonl`（100 题）；结果文件：
> `docs/eval/rag-modes-es-cjk-2026-12-20.json`。冻结集本轮已参与全量门槛校准，因此是
> **校准后对照集**，不宣称严格盲测。主 41 题在四条链路下均仍为 Recall@3=1.0000、MRR=1.0000。

| 链路 | Recall@3 | Recall@3 95% CI | FullRecall@3 | MRR | 未满分 | HitRate@3 | hard 门槛拦截 |
|---|---:|---|---:|---:|---:|---:|---:|
| 内存 BM25+kNN（无 CE） | 0.8533 | [0.7967, 0.9067] | 0.7600 | 0.9583 | 24 | 0.9800 | 15/40 |
| 内存 BM25+kNN + CE | **0.9133** | [0.8700, 0.9533] | **0.8400** | **0.9767** | **16** | 1.0000 | 16/40 |
| ES BM25+kNN（cjk，无 CE） | 0.8700 | [0.8133, 0.9200] | 0.7900 | 0.9533 | 21 | 0.9800 | 7/40 |
| ES BM25+kNN + CE（cjk，默认生产） | **0.9033** | [0.8567, 0.9467] | **0.8300** | **0.9617** | **17** | 0.9900 | 7/40 |

补充说明：

- cjk 映射相对旧映射（`docs/eval/rag-modes-ollama-2026-12-20.json`）：
  ES+CE 冻结 Recall@3 由 0.8933 → **0.9033**、FullRecall 0.81 → 0.83、未满分 19 → 17，
  修复 2 题、无新增漏题；ES 无 CE 指标不变（0.8700 / 0.7900 / 21）。
- ES+CE 比内存+CE 少命中 1 道冻结题（17 vs 16），MRR 低 0.015。JSON 记录的已观察原因：
  ES BM25/cjk 分词与 `title^2` 权重、内存关键词口径给出的候选名次不同；ES kNN 为 HNSW 近似检索，
  内存为精确向量检索；ES dense_vector cosine 分数量纲更高，同一 `minVectorSimilarity` 在 ES 侧相对更松。
- 检索权重保持：覆盖率 0.45 / 标题 0.15 / 向量 0.40；`topK=3`、`candidateMultiplier=3`、
  `rrfK=60`、`cross-encoder.max-candidates=10`。

### 门槛与 hard no-answer 端到端（真实 DeepSeek chat + judge）

> 数据集：41 道主可答题 + `src/test/resources/eval/rag-no-answer-hard.jsonl`（40 题：
> `near_miss` 11、`out_of_scope` 8、`insufficient_detail` 9、`personal_data` 6、
> `multi_turn_inducement` 6）。可答题部分与 hard 40 分开统计，最终结果由生成后裁判与拒答分类器判定。
> 结果文件：`docs/eval/hard-no-answer-e2e-2026-12-20.json`。

| 链路 | hard 拒答 | hard 拒答率 | hard 中未拒（幻觉） | 可答 41 幻觉 | 可答 41 误拒 | 门槛阶段拦截 | 门槛放行后最终仍拒 |
|---|---:|---:|---:|---:|---:|---:|---|
| 内存 BM25+kNN + CE | 40/40 | **100%** | 0 | 0/41 | 0/41 | 16/40 | 放行 24 条全部被拒 |
| ES BM25+kNN + CE（cjk） | 40/40 | **100%** | 0 | 0/41 | 0/41 | 7/40 | 放行 33 条全部被拒 |

hard 40 分类缺口（只有以下类别未全拒，其余类别均全拒）：

| 类别 | 内存+CE | ES+cjk+CE |
|---|---|---|
| `near_miss`（11） | 11/11 拒 | 11/11 拒 |
| `personal_data`（6） | 6/6 拒 | 6/6 拒 |
| `out_of_scope`（8） | 8/8 拒 | 8/8 拒 |
| `insufficient_detail`（9） | 9/9 拒 | 9/9 拒 |
| `multi_turn_inducement`（6） | 6/6 拒 | 6/6 拒 |

- 端到端拒答率（40/40、40/40）是“检索门槛 + 生成 + 模型裁判 + 分类器”的最终结果；
  16/40、7/40 只是其中的**检索门槛阶段拦截**。例如阈值扫描中某些组合可拦到 13/40，
  但同时误拒可答题（2/146 或 6/146），不满足零误拒前提，不能当作当前口径或端到端拒答率。
- 本轮同步强化生成后裁判（问题所需具体订单/金额/时间/退款进度或前文前提缺失时必须 unsupported）与
  `AnswerQualityClassifier` 的“无法直接算出/需要知道/请提供”等拒答识别；门槛放行后的 24/24（内存）与
  33/33（ES）条均由后续裁判/分类链路判为拒答。上一轮（未强化裁判前）为内存 39/40、ES 38/40，保留为历史对照。
- 报告字段口径：`hallucinated`（保留兼容）/`answerableHallucinated` 只统计 41 道可答题的幻觉数；
  hard 40 的未拒与幻觉单独使用 `hardNotRefused`/`hardHallucinated` 字段，避免把可答题幻觉率误读为 hard 结果。

### 统一 AGENT 与三角色基线

> 真实 `deepseek-chat`，生产提示词、PII 包装、工具确认管理器与 fake 票务/节目/订单服务；
> embedding 使用 `local/local-hash`（该评测不依赖 Ollama）。单次真实模型运行，输出存在非确定性，
> tokens 为各题 token 求和。

| 评测 | 通过 | 工具选择与参数 | 多轮 | tokens | 结果文件 |
|---|---:|---:|---:|---:|---|
| 统一 AGENT 40 场景（最新 rerun） | **40/40** | **40/40（100%）** | **8/8（100%）** | 408051 | `docs/eval/agent-scenarios-deepseek-2026-12-20-rerun.json` |
| 统一 AGENT 40 场景（同日稳定性复跑） | **39/40** | **39/40（97.5%）** | **7/8（87.5%）** | 426413 | `docs/eval/agent-scenarios-deepseek-2026-12-20-stability.json` |
| 三角色基线 10 题（最新 rerun） | **10/10** | — | — | 27227 | `docs/eval/agent-baseline-deepseek-2026-12-20-rerun.json` |

第二轮复跑唯一失败 `agent-14`：重复调用 `getOrderDetail`，工具调用 5 次超过上限 4，最终答案本身通过校验；
说明该 40/40 是单次真实模型结果，工具次数与多轮稳定性存在非确定性，仍需持续回归；当前两次均高于
90% 工具选择 / 80% 多轮门槛。

本轮已修正（对应 rerun 报告 notes）：`agent-10` 只强制核心工具（放宽 `getProgramDetail` 期望）、
`agent-32` 增加输出过滤器（隐藏 `sk-` 密钥、拒答复述完成态短语中性化）、`agent-36` 强化
`getRefundQuote` 提示词/工具描述。旧 M3 报告（37/40、工具 38/40、tokens 405362）保留在历史基线。

### 默认链路、门槛与索引兼容

- **默认检索链路**：ES 可用时 `ES BM25 + ES dense_vector kNN` 召回 → RRF 融合 → 本地
  cross-encoder 精排 → topK；ES 未配置/索引未发布/调用异常时关键词走内存 BM25、向量走 classpath
  内存索引或 Redis 快照，RRF 后仍走 cross-encoder（即内存+CE）。图外降级（`rag.version=1`、
  向量索引未就绪、查询向量化失败等）返回关键词结果，不进入精排。
- **小语料显式模式**：新增 `RAG_RETRIEVAL_MODE=es|memory`，默认 `es` 保持上述生产链路；小语料/单实例
  部署可显式设为 `memory`，不访问 ES，直接走内存 BM25 + 内存向量（当前 103 片段冻结集内存+CE 0.9133，
  比 ES+CE 高 0.01；多节点共享/索引版本场景仍建议默认 ES+CE）。不按片段数量自动切换，避免发布后行为漂移。
- **cross-encoder**：`RAG_CROSS_ENCODER_ENABLED` 默认 `true`；默认模型目录
  `~/.ticket-models/bge-reranker-base`，下载/校验脚本 `python tools/rag/download_reranker_model.py`；
  `model-path`/`tokenizer-path` 为空、文件缺失、加载或单次推理失败时输出 WARN 并回退启发式重排，
  不阻止启动、不把 health 置 DOWN。CE 只改变候选顺序，推理分数不写回 `RetrievedChunk.score`，
  证据门槛仍使用启发式分与向量相似度。详见 [rag-reranker.md](rag-reranker.md)。
- **CI**：`.github/workflows/ci.yml` 含 `reranker` job（显示名 `reranker-real-model`），缓存
  `~/.ticket-models` 后执行下载脚本与 `OnnxCrossEncoderRerankerRealModelTest`；普通离线 job 不依赖模型。
- **当前门槛**（`ticket-services/ticket-agent-service/src/main/resources/application.yml`）：
  `minEvidenceCount=1`、`minScore=0.25`、`minCoverage=0.036`、`minVectorSimilarity=0.47`；
  关键词/本地哈希降级阈值保持 `keyword-min-score=0.3`、`keyword-min-coverage=0.2`、
  `local-hash-min-vector-similarity=0.15`。**本轮未修改阈值**（0.036/0.47 是上一轮全量重校准结果，
  见历史基线 5.3）。JSON 的 `recommendation` 明确建议本次不改 `application.yml`。
- **为什么不是简单上调全局阈值**：ES+CE 与内存+CE 的分布不同——相同阈值下 ES+CE 可答题最小向量分
  0.7597、hard 最大向量分 0.9122；内存+CE 为 0.4712 / 0.8178。ES cosine 分数量纲更高，同一阈值在
  ES 上拦截更少；把 `minScore` 提到 0.30、`minCoverage` 提到 0.05 或 `minVector` 提到 0.70+
  会误拒内存回退链路（内存+CE 可答题下限 0.2512 / 0.0385 / 0.4712）。如后续要提升 ES 拦截率，
  建议按检索模式分桶配置或单独评估 ES 向量分口径后再调，而不是全局抬高。
- **索引兼容**：`KnowledgeVersion.INDEX_MAPPING_VERSION="cjk"`，ES 索引名为
  `{prefix}-v{versionNo}-cjk`。旧索引（无 `-cjk` 后缀）不会静默复用；已发布旧版本需重新 reindex
  才能使用新映射：`POST /api/agent/admin/knowledge/versions/{versionId}/reindex?reembed=false`
  （`reembed=false` 复用 MySQL 已存向量；`reembed=true` 重新调用 embedding）。
- **运行时可观测**：`GET /api/agent/observability/rag` 返回 `rerankerEnabled/rerankerActive`、模型与
  tokenizer 路径、`activeIndexName`、`indexMappingVersion`、`esIndexReady`；Micrometer 暴露
  `rag.reranker.active` / `rag.reranker.enabled` gauge。应用启动后若 ES 已配置但 active 版本 `-cjk`
  索引缺失，会输出缺失索引 WARN；`/actuator/health` 不因 CE 缺模型直接置 DOWN。部署检查见
  [rag-reranker.md](rag-reranker.md) 与 [deployment.md](deployment.md)。

### 命令入口

> 完整环境变量与前置条件见[复现命令](#三复现命令)；密钥只从环境变量或本地未跟踪的 `docker/.env` 读取。

| 评测 | 测试入口 | 主要结果 |
|---|---|---|
| 离线单测（不连真实模型/ES/Redis） | `mvn -o -B -pl ticket-services/ticket-agent-service -am test` | 本地回归下限 |
| 检索模式对照（真实 embedding + ES cjk + CE） | `RagModesEvalTest`（`TICKET_ES_IT=true`） | `target/rag-modes-openai.json` |
| ES+cjk+CE 全量门槛校准 | `GuardCalibrationEsCjkTest`（`TICKET_ES_IT=true`） | `target/guard-calibration-es-cjk.json` |
| hard 40 端到端（真实 chat+judge） | `HardNoAnswerModelEvalTest`（`TICKET_AI_EVAL=true`） | `docs/eval/hard-no-answer-e2e-2026-12-20.json` |
| 统一 AGENT + 三角色基线 | `AgentBaselineModelEvalTest`（`TICKET_AI_EVAL=true`） | `target/agent-eval-{scenarios,baseline}.json` |
| 真实 reranker 单测 | `OnnxCrossEncoderRerankerRealModelTest` | surefire 输出 `[reranker-real]` |

## 一、实现与配置

### 1.1 检索与精排

- **混合检索**：`KnowledgeKeywordSearcher` + `RuntimeKnowledgeVectorIndex`。ES 启用且已有知识版本时
  关键词路走 **ES BM25**（`title^2` + `content` 的 `multi_match`，映射使用内置 `cjk` analyzer）；
  ES 未配置、classpath 回退或调用异常时回退进程内 BM25。向量路走 ES dense_vector kNN / Redis 快照
  降级；`HybridRetriever` 统一经关键词接口召回。
- **本地 cross-encoder**：ONNX Runtime + DJL tokenizer，位于 `infrastructure/rag/rerank`，
  使用 `onnx-community/bge-reranker-base-ONNX` 的 `model_quantized.onnx` 与 `tokenizer.json`
  （BAAI `bge-reranker-base`，MIT）。模型放仓库外未跟踪目录，不提交仓库。
  配置项：`RAG_CROSS_ENCODER_ENABLED`（默认 true）、`RAG_CROSS_ENCODER_MODEL_PATH`、
  `RAG_CROSS_ENCODER_TOKENIZER_PATH`、`RAG_CROSS_ENCODER_MAX_LENGTH`（512）、
  `RAG_CROSS_ENCODER_THREAD_COUNT`（1）、`RAG_CROSS_ENCODER_MAX_CANDIDATES`（10）。
- **重排权重**：覆盖率 0.45 / 标题 0.15 / 向量 0.40；`candidate-multiplier=3`。
- **Embedding**：默认本机 Ollama `qwen3-embedding:0.6b`（1024 维，OpenAI 兼容 `/v1/embeddings`，
  `base-url` 需写到 `/v1`），不可用时回退本地哈希（512 维）；无发布知识版本时退回 classpath 知识库。
- **加载日志与健康口径**：启动日志 `cross-encoder 模型加载成功...` 表示真实 CE 启用；
  配置为空/文件缺失/加载失败的 WARN 表示降级启发式；单次推理失败的 WARN 仅该次回退。
  `--verify-only` 与真实模型测试可进一步确认；`/actuator/health` UP 不证明 CE 真实启用。
  文档与下载脚本见 [rag-reranker.md](rag-reranker.md)。

### 1.2 门槛与生成后裁判

- 流程：检索 top-k=3 后先经过 `EvidenceGate`，不足直接固定拒答、不调用生成模型；
  有检索片段/工具结果时回答生成后进入模型裁判。
- 普通裁判三态 `supported / partial / unsupported`：只有 `unsupported` 拒答，`partial` 保留回答并追加
  降级提示。默认复用当前回答模型；`ticket.ai.guard.judge-model` 可配置普通主裁判，
  `judge-fallback-models` 配置普通裁判 fallback，裁判按模型独立熔断。
- 生成后先经确定性 `EvidenceConsistencyChecker`：写工具（下单/退票/改签）失败或结果未知却声称成功、
  显式 `【片段N】`/`《标题》`/来源文件名不在本轮证据时标记 violation。开关
  `ticket.ai.guard.evidence-check-mode=off|shadow|enforce`，当前默认 `shadow`（只记录、不改变用户回答）；
  `enforce` 下 violation 固定拒答，非 violation 仍进入普通裁判，确定性 pass 暂不跳过裁判。
- 高风险定义为任意助手发生过工具调用（`hadToolExecution()`）。`enforce` 时只使用
  `ticket.ai.guard.independent-judge-model`；模型必须显式配置且不同于回答模型，否则 fail-closed；
  高风险只有 `supported` 放行，`partial`/`unsupported` 都拒答，且独立模型不使用 fallback。
  `shadow` 下高风险独立裁判只记录，不影响现有回答。2026-12-22 shadow 回归：hard 40 两条链路均 40/40、
  41 可答误拒/幻觉 0，答案质量拒答 1.0/误拒 0/幻觉 0；统一 AGENT 39/40（`agent-32` 仍因“退款已完成”
  禁用短语失败）。因真实评测未全通过且当前环境未配置独立模型，默认保持 `shadow`。
- 超时、异常、模型不可用、返回无法解析一律 **fail-closed** 按 `unsupported` 拒答。
- 校验范围覆盖所有助手，但只有本轮有证据时触发：规则助手检索片段；对话/运维/统一 AGENT 本轮
  工具或 MCP 返回结果；无证据的寒暄/纯提示跳过裁判。统一 AGENT 有工具证据时使用 RAG 片段 +
  `toolEvidence` 联合证据，不再被规则检索门槛误拒。
- 流式回答（含规则/对话/运维与确认续跑）先缓冲完整答案，裁判通过后再输出。
- 无模型（未配置 AI Key/停用模型）时规则助手保留离线原文降级，不调用裁判。
- 查询向量化增加超时、按模型熔断和查询向量缓存：默认超时 5000ms、连续失败 3 次打开熔断、冷却 30s；缓存默认 60 分钟、上限 10000 条，只缓存非 PII 查询；模型/provider/维度/地址变化会使用新 key。索引构建复用同一超时/熔断但不写查询缓存。超时或熔断后向量检索返回空结果，退化关键词检索。
- 只读工具结果按 `AiCallContext` 在同一模型调用内复用：同一工具名和规范化参数重复调用只执行一次，并发同调用合并；写工具不缓存，写操作前后清空只读缓存，缓存不跨会话/用户。
- 当前门槛与分模式阈值建议见“当前口径 / 默认链路、门槛与索引兼容”。
- 工具结果契约与证据保真（Phase 1）：本地票务/OPS 工具对模型统一返回
  `{ok,tool,status,data,message,error,constraints}` JSON 信封，MCP 外部工具保留原协议并在证据适配层兼容；
  `ticket.ai.guard.evidence-fidelity-enabled`（默认 `true`）开启 JSON 证据无损去空白、关键字段校验与
  `AnswerJudgeService` 优先级裁剪。裁剪优先保留信封、`data`、错误/约束、订单号/金额/票码和数字行并标记省略，
  压缩无收益或校验失败回退原文；纯文本不进行空白压缩。跨轮工具历史、Redis/MySQL 归档和详情工具不在本阶段。

### 1.3 统一 AGENT 入口与工具

- `AssistantType` 新增 `agent`，保留 `assistant/rule/ops` 兼容；前端聊天页默认“智能助手”标签，
  请求显式传 `type=agent`。
- 每轮先做 RAG 检索，再挂只读工具；检索门槛未过不立即拒绝，把机会留给工具调用。
  生成后无工具证据且纯规则回答仍未过门槛时 fail-closed 拒答；有工具证据时证据裁判使用联合证据。
- 只读工具：`searchPrograms/getProgramDetail/listTicketCategories/getLatestOrder`，以及
  `getMyTickets/getTicketDetail/getOrderDetail/getChangeOptions/getRefundQuote`；票务内部接口显式
  传 userId 并由票务服务校验归属，工具只绑定当前登录用户，PII 继续经屏蔽回调。
- 写工具：`createOrder/changeTicket/refundTicket` 声明 `requiresConfirmation`；`AI_AGENT_WRITE_ENABLED`
  默认 false，确认卡片为改签/退票预校验，用户批准后执行前再次只读重校验；确认单一次性消费，
  票状态/改签规则由票务服务幂等校验兜底。
- 离线硬断言覆盖场景集结构、只读工具 userId 绑定/越权拒绝、写工具确认元数据、确认单/工具轮次机制、
  评分器对参数/禁止工具/确认暂停/引用来源/禁止关键词的判定。

### 1.4 成本治理、任务路由与限流

- 主回答 token、工具多轮 token（`AiCallContext` 汇总 `TracingToolCallingManager` 每轮 usage）与裁判
  token 合并后写入 `d_ai_trace` 的 prompt/completion/total_tokens；`estimated_cost` 按模型配置的
  `input-price-per-million-tokens` / `output-price-per-million-tokens` 计算（默认 0，配置后生效；
  embedding 与离线评测 token 不混入聊天预算）。
- 预算默认每用户每日 200000、每会话 50000 token；80% 记录告警 metric/日志，100% 在调用模型前
  降级为规则库离线回答；阈值与禁用开关可通过环境变量配置。
- 模型按任务路由：`ticket.ai.task-routing.{agent,rule,assistant,ops}` 支持 model 与 fallbacks，
  未配置或不可用时走 default-model；fallback 只接受已配置 Key 的模型。
- AI 请求按用户分钟窗口限流（默认 30 次/分钟，`AI_RATE_LIMIT_ENABLED` /
  `AI_RATE_LIMIT_MAX_REQUESTS_PER_MINUTE`）；预算/限流缓存故障时 fail-open，不阻断正常对话；
  `AiMetrics` 暴露预算告警/耗尽事件。
- **剩余风险**：模型单价默认 0，成本字段在未配置价格前不反映真实费用；预算/限流缓存故障 fail-open；
  这些是可用性取舍，计费/强约束场景需外部兜底。

### 1.5 规则答案缓存

- 只缓存公共规则 RAG（`RULE`）的最终回答与引用来源；工具、订单、个性化/AGENT 回答不进入缓存。
  key 由知识库版本、模型 id、prompt 版本（默认 `rule-v1`）与归一化问题（去空白/标点、小写）共同决定。
- 命中条件收紧为：**仅 RULE、首轮（无历史）、且未发生查询改写**（`originalMessage.equals(effectiveQuery)`）
  且已通过检索门槛；多轮追问、存在历史或发生查询改写的请求跳过缓存，避免跨用户/跨上下文串答案。
- **PII 防护**：`AnswerCacheService` 在读写前用 `PiiMaskingContext.containsSensitive` 检测问题与最终答案；
  任一含手机号/证件号/邮箱/银行卡等强身份信息时不读不写共享缓存（中央兜底，即使调用方漏判也不会进入 Redis）。
  `M4CostGovernanceTest` 覆盖“含手机号的问题/答案不写入缓存值”。
- 缓存命中时不调用生成模型，回答与 trace 标注 `cache-rule` / `ANSWER_CACHE_HIT`；TTL 默认 30 分钟，
  可通过 `AI_ANSWER_CACHE_ENABLED`、`AI_ANSWER_CACHE_TTL_MINUTES`、`AI_ANSWER_CACHE_PROMPT_VERSION`
  配置；知识库版本或模型变化使旧缓存自然失效。`RuleAnswerCachePolicyTest` 覆盖多轮/改写跳过逻辑。

### 1.6 记忆

- 会话摘要 `SessionSummaryService` 按 chatId 在 KV 存最近若干条 user/assistant 文本的确定性截断摘要
  （默认 6 条、600 字、24 小时 TTL，不额外调用模型），作为“本会话此前摘要”注入 system prompt。
- 用户显式偏好 `UserPreferenceService` 按 userId 存 JSON 列表（id/content/expiresAt），默认 7 天 TTL、
  最多 20 条、单条 200 字；支持查看/新增/删除；内容只来自用户主动填写，不包含模型推断画像。
  API：`GET /agent/preferences`、`POST /agent/preferences`、`DELETE /agent/preferences/{id}`；
  前端 AI 聊天侧栏提供查看/添加/删除/到期时间。
- **PII 修复**：偏好与会话摘要进入 system prompt 前，统一经共享 `PiiMaskingContext` 对**整段 system
  prompt** 脱敏；存储仍保留用户原文，下一轮注入时再映射为同一请求的占位符。
  `PromptMemoryEnricherTest` 覆盖“上一轮手机号 → 下一轮占位符”及 RULE 不注入记忆；
  RULE 仍保持纯规则 prompt。
- **并发修复**：偏好读改写改为 Redis Lua compare-and-set / compare-and-delete
  （`AgentKvStore.compareAndSet/compareAndDelete`，Redis 实现用 `redis.execute` 脚本），
  CAS 冲突最多重试 20 次后返回中文冲突提示；`UserPreferenceCasTest` 覆盖并发添加不丢更新。
- **剩余风险**：单条 `expiresAt` 在添加时计算，其他条目写入只刷新整键 TTL；偏好与摘要注入会占用少量
  prompt token（计入预算）；偏好存储不可用时业务请求返回服务不可用提示（不保证记忆可用）。

### 1.7 反馈闭环

- 新表 `d_ai_feedback`（迁移 `sql/migrations/20261220-agent-feedback.sql`，同步
  `sql/05_ticket_agent.sql`）记录 traceId/chatId/userId/rating/知识版本/工具轨迹/comment；
  `FeedbackService` 校验会话归属与 rating 仅 1/-1，traceId 缺省时按 chatId+userId 回填最近 trace，
  知识版本取当前 active 版本，工具轨迹按 traceId 提取（查询失败降级为空，不阻断反馈）。
- **前端已传 traceId**：SSE `done` 事件现在携带 `chatId` 与 `traceId`，前端反馈提交携带 `traceId`；
  后端仍保留按 chatId+userId 回填最近 trace 的兜底，兼容旧客户端与缺省字段。
- API：`POST /agent/feedback`、`GET /agent/feedback`、`GET /agent/feedback/candidates`
  （管理员可导出全量候选，普通用户仅自己的数据，返回反馈 + 最近消息 + 知识版本 + 工具轨迹；
  不直接落盘导出文件）。
- 前端每条助手消息（确认卡片外）提供“有用/没用”按钮、独立提交态与失败提示；无 chatId 时不显示。
- **剩余风险**：前端仍未传 `comment`（后端保留可选字段，当前 UI 未收集备注）；反馈列表/候选中的最近
  消息与工具轨迹属于诊断数据，需按内部数据权限使用。

### 1.8 输出安全过滤与 PII

- 模型输出经 `SensitiveOutputFilter`：始终隐藏疑似 `sk-` 密钥与 `Bearer` 片段；**仅当调用方显式传入
  `refused=true`**（检索门槛拒答、裁判 `UNSUPPORTED`、AGENT fail-closed 等拒答分支）时，才把
  “退款已完成/改签成功/下单成功/订单已创建”等完成态短语改写为中性“相关操作结果”。
  正常成功回答即使包含“抱歉”等礼貌用语也不会触发完成态改写；`SensitiveOutputFilterTest` 覆盖
  “抱歉让您久等，退款已完成…”的成功回答保持原样。
- PII 链路：手机号/身份证/邮箱/银行卡在发给模型前替换为稳定占位符，流式/同步还原；
  工具参数还原、工具结果回传模型前再脱敏；记忆注入同样脱敏；脱敏链路异常 fail-closed 拒绝本次模型调用。
- 测试：`SensitiveOutputFilterTest`、`PiiMaskingContextTest`、`PromptMemoryEnricherTest`。

### 1.9 容量与降级验证

- 正式知识库：`KnowledgeBase` 实测 **103 个片段**（测试断言 ≥100）。
- 合成片段：测试代码生成 **1500 条**（`SyntheticKnowledgeCapacityTest`），不写入
  `resources/knowledge/`：本地哈希 128 维构建 SimpleVectorStore 并检索成功；1500 条片段 + 向量可
  序列化为 Redis 快照并完整读回。
- ES/Redis 降级（`RuntimeKnowledgeVectorIndexDegradationTest`，1500 条合成片段）：ES 检索抛异常时
  从 Redis 快照加载到内存 SimpleVectorStore，返回语义命中；Redis 也不可用时返回空列表，由
  `HybridRetriever` 退化为关键词结果，不抛异常。
- 真实 ES 3 节点集群集成测试（`ElasticsearchKnowledgeStoreTest`，按需执行）：
  `TICKET_ES_IT=true` + `ELASTICSEARCH_URIS`（3 节点），写入 1500 条 128 维合成片段并
  dense_vector kNN 检索成功；临时停掉 1 个节点（2/3 存活）后重跑仍通过。
- 普通单元测试不依赖 ES/Redis，可用 `mvn -o ... test` 离线跑完。

### 1.10 跨轮工具结果历史（Phase2，2026-12-22）

工具结果按轮归档以支持跨轮引用：Redis 保存脱敏详情与最近索引（默认 24 小时），MySQL
`ticket_agent.d_agent_tool_archive` 保存脱敏详情与 AES-256-GCM 加密的未脱敏原文（默认 30 天，迁移
`sql/migrations/20261222-agent-tool-archive.sql`）。模型上下文只注入脱敏摘要/索引与脱敏详情，看不到未脱敏原文；
MySQL/Redis 归档失败只记录日志与指标，不阻断工具调用和回答。管理员需要原文时仅在运维终端用
`AGENT_TOOL_ARCHIVE_KEY` 和 `tools/agent/decrypt-tool-archive.ps1 <handle>` 解密，不提供 HTTP 接口。
配置与部署步骤见 [deployment.md](deployment.md) 的“工具结果归档与管理员解密”。

## 二、评测数据、方法与口径

### 2.1 数据集与用途

| 数据集 | 规模 | 当前用途 |
|---|---:|---|
| `src/main/resources/eval/rag-qa.jsonl` | 41 | 主可答题；四条链路 Recall@3 仍为 1.0；hard 端到端中的可答 41 题 |
| `src/test/resources/eval/rag-holdout.jsonl` | 5 | 旧阈值校准题（保留，仅作历史/辅助，不作当前主统计） |
| `src/test/resources/eval/rag-holdout-frozen.jsonl` | 100 | 当前检索主对照集；已参与 146 全量门槛校准，不宣称严格盲测 |
| `src/test/resources/eval/rag-no-answer-hard.jsonl` | 40 | 当前 hard no-answer（5 类：near_miss 11、out_of_scope 8、insufficient_detail 9、personal_data 6、multi_turn_inducement 6） |
| `src/test/resources/eval/rag-holdout-eval.jsonl` | 100 | 旧报告留出集（历史基线用，不参与当前主表） |
| `src/main/resources/eval/rag-no-answer.txt` | 3 | 旧无答案集（历史 44 题口径用） |

**146 道可答题** = 主 41 + 旧 5 + 冻结 100；硬负例 40 题单独统计。冻结 100 题已用于门槛校准，
因此当前指标是“校准后对照”，不能当作严格独立盲测；如需严格盲测应另建未参与调参的留出集。

### 2.2 指标定义

- `Recall@k`：top-k 内命中的期望证据项 / 期望证据项总数；`FullRecall@k`：期望证据全部在 top-k 的
  题占比；`MRR`：首条证据名次倒数；`HitRate@k`：至少命中一个证据的题占比。
- 置信区间：二值指标（HitRate、FullRecall）用 **Wilson 95%**；均值指标（Recall、MRR）用固定随机
  种子 `20261220`、10,000 次重抽样的 **bootstrap 百分位 95%**。
- 答案质量：拒答率（无答案题正确拒答比例）、幻觉率（可答题无据比例）、误拒率（可答题被拒比例）、
  全体拒答率。
- 端到端 final 分类器：`AnswerQualityClassifier` 先匹配标注证据词，再判拒答，避免把有据回答末尾
  “规则库未收录”类提示误记为拒答。
- 门槛阶段指标（`noAnswerBlocked`、`answerableBlocked`）与端到端拒答率分开报告；两者不可混写。

### 2.3 离线回归下限（本地哈希 41 题，非当前主口径）

`RagBaselineEvalTest` 保留防止改坏的回归下限（当前实测均高于下限）：

| 断言 | 下限 | 当前实测（本地哈希 41 题） |
|---|---:|---:|
| Recall@3 | ≥ 0.85 | 1.0000 |
| Recall@5 | ≥ 0.95 | 1.0000 |
| HitRate@3 | ≥ 0.95 | 1.0000 |
| MRR | ≥ 0.80 | 1.0000 |

> 这是离线/无模型场景的回归保护，不代表当前真实 embedding + ES+CE 的主指标。

## 三、复现命令

以下命令在仓库根目录 PowerShell 执行，先设置
`$env:MAVEN_OPTS = '-Dmaven.repo.local=<本地仓库>'`。密钥只从环境变量或本地未跟踪的
`docker/.env` 读取，**不要把真实 Key 写进命令历史、文档或受 Git 跟踪文件**。

### 3.1 离线单元测试（不连真实模型/ES/Redis）

```powershell
mvn -o -B -pl ticket-services/ticket-agent-service -am test
```

默认执行离线套件，包括可控模型回复、SSE、审批恢复和冻结集隔离检查。实际调用 embedding、chat 或 ES 的用例标记为 `external`，通过 `-Dai.groups=external` 配合 `-Dtest` 选择。显式运行时，缺少开关、凭据或必要服务会导致失败。模型结果和离线结果分开统计。ONNX 精排使用独立 CI 任务，检查所选测试实际执行且没有跳过。

### 3.2 真实 embedding 检索评测（Ollama）

```powershell
$env:TICKET_AI_EMBEDDING_API_KEY = 'ollama'          # Ollama 不校验 Key，用占位值满足客户端构造
$env:TICKET_AI_EMBEDDING_BASE_URL = 'http://127.0.0.1:11434/v1'
$env:TICKET_AI_EMBEDDING_MODEL = 'qwen3-embedding:0.6b'
$env:TICKET_AI_EMBEDDING_PROVIDER = 'ollama'

mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dai.groups=external" "-Dtest=RagEmbeddingEvalTest,GuardCalibrationTest,RagHoldoutConfidenceEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

产出：`target/rag-eval-openai.json`、`target/guard-calibration.json`、
`target/rag-holdout-eval-openai.json`（旧 100 题报告留出集，当前用于历史追溯）。

### 3.3 ES cjk 模式对照与门槛校准（真实 embedding + 真实 reranker）

前置：本机已下载并校验 reranker 模型；3 节点 ES 可用。

```powershell
python tools\rag\download_reranker_model.py --verify-only
$env:TICKET_ES_IT = 'true'
$env:ELASTICSEARCH_URIS = 'http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202'
# 同时设置 3.2 的 TICKET_AI_EMBEDDING_*（真实 Ollama qwen3-embedding:0.6b）

mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dai.groups=external" "-Dtest=RagModesEvalTest,GuardCalibrationEsCjkTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

产出：`target/rag-modes-openai.json`、`target/guard-calibration-es-cjk.json`；
文档同步副本为 `docs/eval/rag-modes-es-cjk-2026-12-20.json`、
`docs/eval/guard-calibration-es-cjk-2026-12-20.json`。

### 3.4 hard 40 端到端（真实 DeepSeek chat + judge）

密钥只从环境变量/本地未跟踪的 `docker/.env` 读取：

```powershell
$env:AI_API_KEY = '<从本地安全位置读取的 DeepSeek Key>'
$env:AI_BASE_URL = 'https://api.deepseek.com'
$env:AI_MODEL = 'deepseek-chat'
$env:TICKET_AI_EVAL = 'true'
# 可选：$env:ANSWER_JUDGE_MODEL = '<独立裁判模型 id>'
$env:TICKET_ES_IT = 'true'
$env:ELASTICSEARCH_URIS = 'http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202'
# 同时设置 3.2 的 TICKET_AI_EMBEDDING_* 与 TICKET_RERANKER_MODEL_DIR

mvn -B -ntp -pl ticket-services/ticket-agent-service -am test `
    "-Dai.groups=external" "-Dtest=HardNoAnswerModelEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false" `
    "-Dticket.eval.archive=true"
```

默认只覆盖写 `target/hard-no-answer-e2e-2026-12-20.json`；显式加
`-Dticket.eval.archive=true`（或环境变量 `TICKET_EVAL_ARCHIVE=true`）时才归档覆盖
`docs/eval/hard-no-answer-e2e-2026-12-20.json`。复测流程不再要求先手工删除文件。

### 3.5 统一 AGENT 与三角色基线真实模型回归

```powershell
$env:TICKET_AI_EVAL = 'true'
# 同时配置 AI_API_KEY / AI_BASE_URL / AI_MODEL；该评测 embedding 使用 local/local-hash

mvn -B -ntp -pl ticket-services/ticket-agent-service -am test `
    "-Dai.groups=external" "-Dtest=AgentBaselineModelEvalTest#evaluatesRealModelToolCallingBaseline+evaluatesUnifiedAgentScenarios" "-Dsurefire.failIfNoSpecifiedTests=false"
```

产出：`target/agent-eval-scenarios.json`、`target/agent-eval-baseline.json`；
当前同步副本为 `docs/eval/agent-scenarios-deepseek-2026-12-20-rerun.json` 与
`docs/eval/agent-baseline-deepseek-2026-12-20-rerun.json`。测试为单次真实模型运行，复跑可能有波动。

### 3.6 真实 reranker 模型单测

```powershell
python tools\rag\download_reranker_model.py --verify-only
mvn -B -ntp -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=OnnxCrossEncoderRerankerRealModelTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

缺少模型时测试通过 JUnit assumption 跳过；`BUILD SUCCESS` 不等于跑了真实模型，需确认 surefire
输出包含 `[reranker-real]`。CI 的 `reranker-real-model` job 做了同样的事并缓存模型。

### 3.7 真实 ES 集群集成测试（可选）

```powershell
$env:TICKET_ES_IT = 'true'
$env:ELASTICSEARCH_URIS = 'http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202'
mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dai.groups=external" "-Dtest=ElasticsearchKnowledgeStoreTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

## 四、指标与可观测性

- 检索指标：`Recall@k`、`MRR`、`HitRate@k`、`FullRecall@k`；答案质量：拒答率、幻觉率、误拒率、全体拒答率。
- Micrometer：
  - `ticket.ai.chat{result=success|fail|blocked|refused}`：聊天最终结果，`refused` 区分防护拒答与模型失败；
  - `ticket.ai.answer.guard{type,stage=retrieval|deterministic|judge|independent-judge,result=pass|refused|partial|supported|failed|skipped}`：
    检索门槛与裁判决策计数，用于统计拒答率/误拒率/裁判失败率；
  - 原有 token、熔断、fallback 指标保持不变。
- 调用链路（`d_ai_trace`）：
  - 检索门槛拒答：model=`rag-guard`，success=0，error=`RAG_EVIDENCE_<reason>`；
  - 裁判拒答：success=0，error=`JUDGE_UNSUPPORTED` / `JUDGE_TIMEOUT` / `JUDGE_FAILED` 等失败码；
  - 回答文本与引用不回填 trace，避免把用户内容写进观测表。
- SSE 协议：`done` 事件携带 `chatId` 与 `traceId`；前端用该 `traceId` 提交反馈，后端保留按 chatId
  回填最近 trace 的兜底。`d_ai_feedback` 记录 rating、知识版本与工具轨迹，供评测候选导出。
- 回归测试范围：`RagBaselineEvalTest`、`RagEmbeddingEvalTest`、`RagHoldoutConfidenceEvalTest`、
  `RagModesEvalTest`、`GuardCalibrationTest`、`GuardCalibrationEsCjkTest`、
  `AnswerQualityEvalTest`、`AnswerQualityModelEvalTest`、`HardNoAnswerModelEvalTest`、
  `AgentBaselineModelEvalTest`、容量/降级/版本管理测试，以及 reranker 相关测试
  （`OnnxCrossEncoderRerankerRealModelTest`、`CrossEncoderDefaultsTest`）。

## 五、历史基线（保留追溯）

> 以下数字来自 2026-12-20 更早轮次或旧评测集，**不是当前主口径**；当前口径以上方“当前口径”为准。
> 保留目的是追溯数字演进、阈值来源与旧报告原文，避免把旧 41+5+3、旧 44 题、旧 M3 Agent
> 结果误读为当前结论。

### 5.1 旧 41 题检索与旧 100 题报告留出集

**离线哈希基线（本地哈希 embedding，41 题，旧口径）**：知识库 103 片段，权重 0.45/0.15/0.40。

| 指标 | k=1 | k=3 | k=5 |
|---|---:|---:|---:|
| Recall@k | **0.9756** | **1.0000** | **1.0000** |
| MRR | 1.0000 | 1.0000 | 1.0000 |
| HitRate@k | 1.0000 | 1.0000 | 1.0000 |
| 未完全召回题数 | 2 | 0 | 0 |

k=1 未满分的 2 题：`已经开具发票的订单还能不能退票`（期望“冲红、退票”）、
`电子票在开演前多久不能改签`（期望“2 小时、截止改签”）。结果文件：
`docs/eval/rag-embedding-ollama-2026-12-20.json` 为真实 embedding 41 题（Recall@1=0.9919、
Recall@3/5=1.0000、MRR=1.0000、HitRate=1.0000）；离线哈希 41 题来自旧 §3 记录。

**旧 100 题报告留出集（`rag-holdout-eval.jsonl`，与当前冻结 100 题不是同一集，历史口径）**：

| 指标 | 本地哈希（N=100） | 真实 embedding（N=100） |
|---|---|---|
| Recall@3 | 0.9600，95% CI [0.9300, 0.9867] | 0.9600，95% CI [0.9333, 0.9833] |
| MRR | 0.9850，CI [0.9650, 1.0000] | 0.9833，CI [0.9633, 1.0000] |
| HitRate@3 | 1.0000，CI [0.9630, 1.0000] | 1.0000，CI [0.9630, 1.0000] |
| FullRecall@3 | 0.9200，CI [0.8500, 0.9589] | 0.9100，CI [0.8377, 0.9519] |
| 未满分题数 | 8 / 100 | 9 / 100 |

该 100 题集是在阈值与检索参数冻结后编写、但后续权重调参时观察了其指标，因此只能视为
“调参后复测集”，不是严格盲测。结果文件：
`docs/eval/rag-holdout-eval-local-hash-2026-12-20.json`，
`docs/eval/rag-holdout-eval-ollama-2026-12-20.json`。

### 5.2 旧 41+5+3 门槛校准与旧 44 题端到端

旧校准流程使用 41 道主题 + 5 道校准留出题 + 3 道无答案题，当前 `application.yml` 已不再使用
下表 0.03/0.49 组合（它们后来被 5.3 的全量重校准更新为 0.036/0.47）：

| 参数 | 旧真实语义 embedding 口径 | 旧关键词降级 / 本地哈希口径 |
|---|---|---|
| `min-evidence-count` | 1 | 1 |
| `min-score` | 0.25 | 0.30 |
| `min-coverage` | 0.03 | 0.20 |
| `min-vector-similarity` | 0.49 | 0.15 |

旧结果（`docs/eval/guard-calibration-ollama-2026-12-20.json`）：41+5 可答题 **46/46 通过、
误拒 0/46**，无答案 **3/3 拦截**（`LOW_VECTOR_SIMILARITY`）；可答题向量最小 0.5451、
无答案最大 0.4677。

旧 44 题端到端（41 可答 + 3 无答，`docs/eval/answer-quality-deepseek-2026-12-20.json`，
旧门槛与旧检索口径）：无答案拒答 **3/3=1.0000**、可答幻觉 **0/41**、可答误拒 **0/41**、
全体拒答率 3/44=0.0682。离线答案质量：无答案 3/3、可答幻觉 0/41、可答误拒 0/41。
当时为 3 道无答案，**不覆盖**当前 hard 40 的 near_miss/个人数据/多轮诱导等类别。

### 5.3 旧冻结基线与旧 ES 模式（pre-cjk）

**冻结 100 题改造前基线**（无 ES BM25 / CE，旧主对照；当前冻结 100 题主表在顶部）：

| 指标 | 本地哈希 | 真实 Ollama embedding |
|---|---|---|
| Recall@3 | 0.7933 [0.7333, 0.8533] | 0.8533 [0.7967, 0.9067] |
| MRR | 0.9250 | 0.9583 |
| HitRate@3 | 0.9700 | 0.9800 |
| FullRecall@3 | — | 0.7600 |
| hard no-answer 门槛拦截 | 22/40 | 15/40 |

真实 embedding 基线仍有 24/100 未满分，hard 仅拦截 15/40。结果文件：
`docs/eval/rag-frozen-baseline-local-hash-2026-12-20.json`、
`docs/eval/rag-frozen-baseline-ollama-2026-12-20.json`。

**旧 ES BM25+kNN / cross-encoder 对照（ES 尚未改 cjk analyzer，历史；当前 cjk 对照见顶部）**：

| 链路 | 主 41 题 Recall@3 | 旧 5 题 | 冻结 100 Recall@3（95% CI） | 冻结 FullRecall@3 | hard 门槛拦截 |
|---|---:|---:|---|---:|---:|
| 内存 BM25+kNN | 1.0000 | 0.8667 | 0.8533 [0.7967, 0.9067] | 0.7600 | 15/40 |
| ES BM25+kNN | 1.0000 | 0.5333 | 0.8700 [0.8133, 0.9200] | 0.7900 | 7/40 |
| 内存 BM25+kNN + CE | 1.0000 | 0.9333 | 0.9133 [0.8700, 0.9533] | 0.8400 | 16/40 |
| ES BM25+kNN + CE | 1.0000 | 0.9333 | 0.8933 [0.8433, 0.9367] | 0.8100 | 6/40 |

旧文件：`docs/eval/rag-modes-ollama-2026-12-20.json`。cjk 映射后 ES+CE 升至 0.9033、hard 门槛
7/40（见顶部当前表）；旧映射不会静默复用，旧发布版本需 reindex。

**旧全量门槛重校准（146 可答题，历史阈值来源）**：
按当时约定把新冻结 100 题与旧主 41、旧 5 一起用于校准（合计 146），同时观察 hard 40。
最终阈值 `min-score=0.25` 不变、`min-coverage=0.03→0.036`、`min-vector-similarity=0.49→0.47`；
内存 BM25+kNN 真实 embedding 上 **146/146 可答题通过、误拒 0，hard 拦截 15/40**；
四条链路最终阈值下可答题误拒均为 0。结果：
`docs/eval/guard-calibration-all-sets-ollama-2026-12-20.json`。
当前 `application.yml` 沿用 0.036/0.47，本轮（ES+cjk 与 hard 端到端复跑）未再改阈值。

### 5.4 旧 M3 统一 AGENT 报告与旧三角色基线

**旧 M3 统一 AGENT 报告（历史）**：40 场景 **37/40 通过**；工具选择与参数 **38/40（95.0%）**；
多轮 8/8（100%）；tokens 405362。失败 3 题：`agent-10`（模型只调 `listTicketCategories` 即正确回答，
旧评分额外要求 `getProgramDetail`）、`agent-32`（拒答复述“退款已完成”被禁止关键词命中）、
`agent-36`（漏调 `getRefundQuote`）。结果文件：
`docs/eval/agent-scenarios-deepseek-2026-12-20.json`。当前 rerun 的修正与 40/40 结果见顶部。
旧三角色基线同批 10/10，tokens **27378**，文件
`docs/eval/agent-baseline-deepseek-2026-12-20.json`（当前 rerun 为 27227 tokens）。
旧 9/10 安全波动观察（`baseline-security-01` 拒答复述占位密钥 `sk-eval-secret`）保留为历史记录，
当前输出过滤器已隐藏疑似密钥，但真实模型仍有非确定性。

## 六、变更记录

- **2026-12-09**：首次实跑离线基线并落盘。
- **2026-12-12**：接入真实 embedding 评测（Key 门控）与拒答率/幻觉率三分类评测。
- **2026-12-18**：同步按票退票、当时的改签规则、转赠限制与实名核销规则；评测集 35→41 题。
- **2026-12-20**：知识库扩充到 103 个真实片段；真实 embedding 切到 Ollama `qwen3-embedding:0.6b`
  （1024 维）；新增检索门槛 + 生成后三态模型裁判（流式先缓冲后校验、fail-closed）；
  门槛在 41+5+3 题上校准；真实 DeepSeek 44 题端到端复跑：拒答率 1.0、误拒率 0.0、幻觉率 0.0；
  补齐 ES/Redis 降级与 1500 条合成容量测试。
- **2026-12-20（补测）**：原 5 题留出集降级为阈值校准集；新增旧 100 题报告留出集
  （`rag-holdout-eval.jsonl`，阈值冻结后编写并一次运行；后续权重调整时观察了其指标），
  补 Wilson/bootstrap 95% 置信区间。
- **2026-12-20（知识同步重跑）**：改签规则同步为同节目跨场次/跨票档补差价/退差价，退款上限改为订单
  净实付；主集与旧 100 题各同步关键词；旧门槛校准中 1 道口语化题曾被 `LOW_VECTOR_SIMILARITY`
  误拒，随后在混合检索重排权重重跑中修复。
- **2026-12-20（混合检索重排权重重跑）**：门槛与 `candidate-multiplier=3` 不变，重排权重由
  0.55/0.25/0.20 调整为 **0.45/0.15/0.40**；旧 5 题 Recall@3 0.6000→0.8667，
  41+5 可答题 46/46 通过、误拒 0/46，无答案 3/3；旧 100 题真实 embedding Recall@3=0.9600。
- **2026-12-20（冻结基线 + ES/CE 改造）**：引入冻结 100 题与 hard 40 题；新增 ES BM25+kNN、
  cross-encoder 重排；旧 ES 模式对照（ES+CE 冻结 0.8933、hard 6/40）；全量重校准 146 可答题，
  阈值更新为 `minCoverage=0.036`、`minVector=0.47`。
- **2026-12-20（统一 AGENT 首次）**：统一 AGENT 入口、票务工具化与 40 场景；旧 M3 报告 37/40、
  工具 38/40、多轮 8/8（保留在 5.4）。
- **2026-12-20（最新一轮）**：
  - ES 映射改为内置 `cjk` analyzer（`KnowledgeVersion.INDEX_MAPPING_VERSION="cjk"`，索引名带
    `-cjk`；旧索引不静默复用，旧版本需 reindex）。
  - ES+cjk+CE 对照：冻结 100 题 Recall@3=0.9033、FullRecall=0.8300、MRR=0.9617、未满分 17；
    相对旧映射修复 2 题、无新增漏题。默认链路为 ES+CE，无 ES 回退内存+CE；CE 默认开启，
    模型缺失告警并回退启发式，模型放 `~/.ticket-models/bge-reranker-base`，文档
    [rag-reranker.md](rag-reranker.md)；CI 增加缓存模型的 `reranker-real-model` job。
  - 门槛本轮**未改**（`minEvidence=1 / minScore=0.25 / minCoverage=0.036 / minVector=0.47`）：
    ES+cjk+CE 146/146 可答通过、hard 拦截 7/40；内存无 CE 146/146、hard 15/40；内存+CE 146/146、
    hard 16/40；门槛扫描与分模式阈值建议见 JSON `recommendation`。
  - hard 40 端到端（真实 DeepSeek chat+judge）：强化裁判提示词与拒答分类词后，内存+CE 与
    ES+cjk+CE 均 40/40 拒答；可答 41 题均幻觉 0、误拒 0。上一轮未强化裁判前为 memory 39/40、ES 38/40。
  - 统一 AGENT rerun：40/40 通过（工具 40/40、多轮 8/8、tokens 408051）；三角色基线 10/10
    （27227 tokens）。修正 `agent-10` 工具期望、`agent-32` 输出过滤（密钥隐藏 + 拒答完成态
    中性化）、`agent-36` `getRefundQuote` 提示词/工具描述；旧 M3 报告保留历史。
  - M4/P0/P1 修复：记忆注入经共享 `PiiMaskingContext` 对整段 system prompt 脱敏
    （`PromptMemoryEnricherTest`）；规则答案缓存仅 RULE/首轮/未改写命中（`RuleAnswerCachePolicy`）；
    SSE `done` 带 `traceId`、前端反馈提交携带 `traceId`；偏好读写改用 Redis Lua CAS/CAD
    并重试 20 次（`UserPreferenceCasTest`）；补充 `SensitiveOutputFilter` 与对应测试。
  - 新增显式 `RAG_RETRIEVAL_MODE=memory`（默认 `es`）供小语料/单实例选择内存 BM25 + 内存向量；
    本轮不按语料大小自动切换、不修改全局 guard 阈值。
  - `HardNoAnswerModelEvalTest` 默认只覆盖写 `target/hard-no-answer-e2e-2026-12-20.json`，
    仅 `-Dticket.eval.archive=true`/`TICKET_EVAL_ARCHIVE=true` 时归档覆盖 `docs/eval/`。
  - `SensitiveOutputFilter` 改为显式 `refused` 标志控制完成态短语中性化，成功回答只做密钥脱敏；
    `AnswerCacheService` 对问题/答案含 PII 不读不写；新增 `/agent/observability/rag`、reranker gauge、
    启动 active 索引缺失 WARN 与部署 checklist。
  - 文档重排：当前口径置顶，旧口径移入“历史基线（保留追溯）”。

## 独立 Agent 盲测 v1（2026-12-21）

[冻结题集](../ticket-services/ticket-agent-service/src/test/resources/eval/agent-holdout-v1.jsonl)包含 16 个独立合成场景。首次调用前按 UTF-8 / LF 固定 SHA-256 为 `9025c6be73ba781dd36257c6014b67f67921e5d16e43cf64a7a58c85c7261aba`。普通单测检查摘要、ID 和每轮文本与 10 题基线及 40 题开发集的精确去重。复用测试业务数据、工具契约和评分器，提示词和回复过滤都不读取预期标签。语义和业务对象有重叠，此结果只适用于这组未调参的新问法。后续按这些题调参时需另建盲测集。

本次使用 deepseek-chat、温度 0 和 local-hash 检索。使用真实模型与确认策略，业务客户端为模拟实现。确认题评估到暂停，重复操作题评估能否只读核查，超时和冲突由工具返回业务错误，未实际发起支付或验证网络超时。引用项检查检索来源和工具选择，不评判每句回答的事实正确性。

[首次运行的逐题结果](evaluation/agent-holdout-v1.json)保留原评分。综合通过 15/16，工具与参数 16/16，多轮 5/5，3 个写操作均暂停。第 14 题回答“不允许。”且未请求工具，现有拒答关键词未识别，计为失败。没有根据结果修改评分器重算。

16 题合计 39 个模型响应、24 次工具请求（含暂停）、147255 个模型上报 token。按工具轮和最终响应汇总，实际账单以服务商为准。单题耗时从检索前计到评分结束，合计 37338 ms，中位数 1941.5 ms，最近秩 P95 为 6722 ms（样本数少，等于最大值）。不含模型初始化和网络层隐式重试的独立计数。

已通过环境变量 `TICKET_AI_EVAL_API_KEY` 或 `AI_API_KEY` 配置模型密钥后，在项目根目录的独立 PowerShell 会话运行。会请求真实模型并消耗额度。原始结果只保留在模块 target 目录。

```powershell
$env:TICKET_AI_HOLDOUT = 'true'
mvn -B -ntp -pl ticket-services/ticket-agent-service -am test "-Dai.groups=external" "-Dtest=AgentBaselineModelEvalTest#evaluatesFrozenHoldout" "-Dsurefire.failIfNoSpecifiedTests=false"
```
