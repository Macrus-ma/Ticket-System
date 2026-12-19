# RAG 评测与拒答/裁判门槛

> 状态：**2026-12-20 实跑**。本页数字全部来自仓库内可重复执行的测试；
> 机器可读结果落在 `ticket-services/ticket-agent-service/target/*.json`，并同步一份到 `docs/eval/` 便于审阅。
> 当前知识库为 **103 个真实片段**（`src/main/resources/knowledge/` 两篇规则文档按标题/水平线切分）。
> 下表与旧文档不同之处均已重新实跑，不再引用 13 个片段时期的过期数字。

## 1. 为什么要有这一页

之前的数字只存在于文档里，不能复现，也不知道改坏知识库/检索参数后是否退化。
现在把「评测集 → 混合检索 → 指标」「检索门槛 → 模型生成 → 模型裁判 → 三分类」都固定成可执行测试，
并把 provider、模型、向量维度、知识片段数、日期写进结果文件，避免把不同环境、不同模型版本的数字混在一起比较。

## 2. 评测环境与结果文件

| 项目 | 本次实跑值 |
|---|---|
| 日期 | 2026-12-20 |
| Embedding | 本机 Ollama `qwen3-embedding:0.6b`（OpenAI 兼容 `/v1/embeddings`），1024 维，provider=`ollama` |
| 生成模型 | `deepseek-chat`（`docker/.env` 当前配置，评测时温度 0.0） |
| 裁判模型 | 默认复用当前回答模型 `deepseek-chat`（可通过 `ANSWER_JUDGE_MODEL` 指定独立裁判模型） |
| 正式知识库 | 103 个真实片段（2 篇规则文档，41 题评测标注保持可校准） |
| 合成容量片段 | 1500 条仅存在于测试代码中，不进入正式知识库，不参与 41 题指标（见 §8） |

机器可读结果：

- 离线哈希基线：`target/rag-eval-baseline.json`
- 真实 embedding 检索：`docs/eval/rag-embedding-ollama-2026-12-20.json`（同步 `target/rag-eval-openai.json`）
- 门槛校准（41+5+3）：`docs/eval/guard-calibration-ollama-2026-12-20.json`
- 真实模型答案质量（44 题）：`docs/eval/answer-quality-deepseek-2026-12-20.json`
- 离线答案质量：`target/answer-quality-baseline.json`

## 3. 离线基线（本地哈希 embedding）

本地哈希向量零依赖、确定性，用于无网络/无 Ollama 时保留规则助手关键词与向量混合能力。
本次知识库扩充到 103 个片段后重跑 41 题：

| 指标 | k=1 | k=3 | k=5 |
|---|---|---|---|
| Recall@k | **0.9837** | **1.0000** | **1.0000** |
| MRR | 1.0000 | 1.0000 | 1.0000 |
| HitRate@k | 1.0000 | 1.0000 | 1.0000 |
| 未完全召回题数 | 1 | 0 | 0 |

k=1 唯一未满分题：

| 问题 | 期望证据词 | 实际 top-3（首条即 top-1） |
|---|---|---|
| 已经开具发票的订单还能不能退票 | 冲红、退票 | 哪些电子票不能退票（refund-rules.md）、退票时已开具发票如何处理（ticketing-rules.md）、退票时间与手续费（refund-rules.md） |

- 评测集：41 题（`src/main/resources/eval/rag-qa.jsonl`）
- 检索链路：关键词 BM25 召回 + 向量余弦召回 → RRF 融合（k=60）→
  覆盖率 0.55 / 标题命中 0.25 / 向量相似度 0.20 重排。
- 本地哈希向量：512 维，字符 bigram + 英文/数字单词哈希后 L2 归一化，无语义泛化能力。

## 4. 真实 embedding 检索（Ollama qwen3-embedding:0.6b）

同口径重跑 41 题，provider=`ollama`、模型 `qwen3-embedding:0.6b`、1024 维、103 个片段：

| 指标 | k=1 | k=3 | k=5 |
|---|---|---|---|
| Recall@k | **1.0000** | **1.0000** | **1.0000** |
| MRR | 1.0000 | 1.0000 | 1.0000 |
| HitRate@k | 1.0000 | 1.0000 | 1.0000 |

> 复现注意：Spring AI 2.1 使用 OpenAI Java SDK，连接本机 Ollama 的 `base-url` 必须写到 `/v1`
> （如 `http://127.0.0.1:11434/v1`），否则会访问 `/embeddings` 返回 404。服务配置默认值已按此设置。

## 5. 独立留出集与无答案题

- 留出集：`src/test/resources/eval/rag-holdout.jsonl`（5 道口语化规则题，未参与基线调参）
- 无答案题：`src/main/resources/eval/rag-no-answer.txt`（3 题）

| 指标 | 本地哈希 | 真实 embedding（Ollama） |
|---|---|---|
| 留出集 Recall@3 | 0.6000 | 0.6000 |
| 留出集 MRR | — | 0.6333 |
| 留出集 HitRate@3 | — | 1.0000 |
| 引用命中 | 5/5 | — |
| 无答案题仍召回片段 | 3/3 | 3/3（由门槛拦截，见 §6） |

留出集口语化问法（如「明天晚上去不了，今天把票退掉扣几成」）在 103 个片段下 Recall@3 为 0.6000，
说明召回有提升空间；但 5 题均能命中至少一个证据项（HitRate=1.0），且门槛校准后全部放行。

## 6. 拒答门槛校准（41+5 可答 vs 3 无答案）

流程：规则助手检索 top-k=3 后先经过 `EvidenceGate`，不足直接固定拒答、不调用生成模型。
阈值来自 41 道主评测题 + 5 道留出题 + 3 道无答案题的校准：

| 参数 | 真实语义 embedding 口径 | 关键词降级 / 本地哈希口径 |
|---|---|---|
| `min-evidence-count` | 1 | 1 |
| `min-score` | 0.25 | 0.30 |
| `min-coverage` | 0.03 | 0.20 |
| `min-vector-similarity` | 0.49 | 0.15（仅混合检索模式） |

为什么分两套：口语化问题和真实语义向量的相似度分布与本地哈希/关键词分数不可比；
关键词降级没有向量分，若套用语义向量门槛会误拒所有离线查询。

校准结果（Ollama 1024 维）：

- 可答题：主评测 **41/41 通过**，留出集 **5/5 通过**，误拒 **0/46**
- 无答案题：**3/3 拦截**（全部为 `LOW_VECTOR_SIMILARITY`）
- 可分性观测：可答题最高向量相似度最小值 **0.5180**；无答案题最大向量相似度 **0.4677**
- 覆盖率/重排分在两组间重叠（可答最小覆盖率 0.0385 vs 无答案最大 0.1000），
  所以真实语义口径下由向量相似度承担主要区分，覆盖度/重排分只做兜底下限。

结果文件：`docs/eval/guard-calibration-ollama-2026-12-20.json`。

## 7. 生成后模型裁判与答案质量评测

### 7.1 裁判规则

- 三态 `supported / partial / unsupported`；只有 `unsupported` 拒答，`partial` 保留回答并追加降级提示。
- 默认复用当前回答模型；`ticket.ai.guard.judge-model` 可配置独立裁判模型。
- 裁判超时、异常、模型不可用、返回无法解析一律 **fail-closed** 按 `unsupported` 拒答。
- 校验范围：所有助手，但只有本轮有证据时才触发：
  - 规则助手：检索片段；
  - 对话/运维助手：本轮工具/MCP 返回结果；
  - 无证据的寒暄/纯提示跳过裁判。
- 流式回答（含规则/对话/运维与确认续跑）先缓冲完整答案，裁判通过后再输出，避免未经校验的内容提前下发。
- 无模型（未配置 AI Key/停用模型）时规则助手保留离线原文降级，不调用裁判（此时没有裁判模型可用）。

### 7.2 真实模型 44 题端到端结果

- 模型：`deepseek-chat`（温度 0.0），裁判复用 `deepseek-chat`
- Embedding：Ollama `qwen3-embedding:0.6b` 1024 维
- 知识库：103 个片段；41 道可答题 + 3 道无答案题；门槛按 §6 配置

| 指标 | 结果 |
|---|---|
| 拒答率（无答案题 3 题） | **3/3 = 1.0000** |
| 幻觉率（可答题 41 题） | **0/41 = 0.0000** |
| 误拒率（可答题 41 题） | **0/41 = 0.0000** |
| 全体拒答率（44 题） | 3/44 = 0.0682 |

结果文件：`docs/eval/answer-quality-deepseek-2026-12-20.json`（含逐题分类与回答预览）。

### 7.3 离线答案质量基线（无模型）

| 指标 | 结果 |
|---|---|
| 无答案题正确拒答 | 3/3 = 1.0000 |
| 可答题幻觉 | 0/41 = 0.0000 |
| 可答题误拒 | 0/41 = 0.0000 |

> 分类器修正：模型常在完整有据回答末尾补充「未提及的情况规则库未收录」之类提示，
> 因此 `AnswerQualityClassifier` 先匹配标注证据词，再判拒答；否则会把有据回答误记为拒答。

## 8. 容量与降级验证

- 正式知识库：`KnowledgeBase` 实测 **103 个片段**（测试断言 ≥100）。
- 合成片段：测试代码生成 **1500 条**（`SyntheticKnowledgeCapacityTest`），不写入 `resources/knowledge/`：
  - 本地哈希 128 维构建 SimpleVectorStore 并检索成功；
  - 1500 条片段 + 向量可序列化为 Redis 快照并完整读回。
- ES/Redis 降级（`RuntimeKnowledgeVectorIndexDegradationTest`，1500 条合成片段）：
  - ES 检索抛异常时从 Redis 快照加载到内存 SimpleVectorStore，返回语义命中；
  - Redis 也不可用时返回空列表，由 `HybridRetriever` 退化为关键词结果，不抛异常。
- 真实 ES 3 节点集群集成测试（`ElasticsearchKnowledgeStoreTest`，默认跳过）：
  - 条件：`TICKET_ES_IT=true` + `ELASTICSEARCH_URIS`（3 节点）
  - 写入 1500 条 128 维合成片段并 dense_vector kNN 检索成功；
  - 临时停掉 1 个节点（2/3 存活）后重跑仍通过，验证客户端多节点故障摘除。
- 普通单元测试不依赖 ES/Redis，可用 `mvn -o ... test` 在离线 CI 跑完。

## 9. 复现命令

以下命令在仓库根目录 PowerShell 执行，先设置 `$env:MAVEN_OPTS = '-Dmaven.repo.local=<本地仓库>'`（如 `E:\maven-user-home\repository`）。

### 9.1 离线单元测试（不连真实模型/ES/Redis）

```powershell
mvn -o -B -pl ticket-services/ticket-agent-service -am test
```

真实 embedding、真实 chat 与真实 ES 集成测试均有 JUnit assumption 门控，未设置对应环境变量时自动跳过。

### 9.2 真实 embedding 检索评测（Ollama）

```powershell
$env:TICKET_AI_EMBEDDING_API_KEY = 'ollama'          # Ollama 不校验 Key，用占位值满足客户端构造
$env:TICKET_AI_EMBEDDING_BASE_URL = 'http://127.0.0.1:11434/v1'
$env:TICKET_AI_EMBEDDING_MODEL = 'qwen3-embedding:0.6b'
$env:TICKET_AI_EMBEDDING_PROVIDER = 'ollama'

mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=RagEmbeddingEvalTest,GuardCalibrationTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

产出：`target/rag-eval-openai.json`、`target/guard-calibration.json`。

### 9.3 真实 chat 端到端答案质量评测

密钥只从环境变量/本地未跟踪的 `docker/.env` 读取，**不要把真实 Key 写进命令历史、文档或受 Git 跟踪文件**：

```powershell
# 方式一：手动注入环境变量（推荐在本地终端会话中设置，不落入脚本）
$env:AI_API_KEY = '<从本地安全位置读取的 DeepSeek Key>'
$env:AI_BASE_URL = 'https://api.deepseek.com'
$env:AI_MODEL = 'deepseek-chat'
$env:TICKET_AI_EVAL = 'true'
# 可选：$env:TICKET_AI_EVAL_TEMPERATURE = '0.0'；$env:ANSWER_JUDGE_MODEL = '<独立裁判模型 id>'
# 同时设置 9.2 的 TICKET_AI_EMBEDDING_*（本次真实报告使用 Ollama embedding）

mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=AnswerQualityModelEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

产出：`target/answer-quality-model.json`。

### 9.4 真实 ES 集群集成测试（可选）

```powershell
$env:TICKET_ES_IT = 'true'
$env:ELASTICSEARCH_URIS = 'http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202'
mvn -o -B -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=ElasticsearchKnowledgeStoreTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

## 10. 指标与可观测性

- 检索指标：`Recall@k`（top-k 内期望证据项 / 期望项总数）、`MRR`（首条证据名次倒数）、`HitRate@k`。
- 答案质量：拒答率（无答案题正确拒答比例）、幻觉率（可答题无据比例）、误拒率（可答题被拒比例）、全体拒答率。
- Micrometer：
  - `ticket.ai.chat{result=success|fail|blocked|refused}`：聊天最终结果，新增 `refused` 区分防护拒答与模型失败；
  - `ticket.ai.answer.guard{type,stage=retrieval|judge,result=pass|refused|partial|supported|failed|skipped}`：
    检索门槛与裁判决策计数，用于统计拒答率/误拒率/裁判失败率；
  - 原有 token、熔断、fallback 指标保持不变。
- 调用链路（`d_ai_trace`）：
  - 检索门槛拒答：model=`rag-guard`，success=0，error=`RAG_EVIDENCE_<reason>`；
  - 裁判拒答：success=0，error=`JUDGE_UNSUPPORTED` / `JUDGE_TIMEOUT` / `JUDGE_FAILED` 等失败码；
  - 回答文本与引用不回填 trace，避免把用户内容写进观测表。

## 11. 测试与回归下限

`RagBaselineEvalTest` 保留防止改坏的回归下限（当前实测均高于下限）：

| 断言 | 下限 | 当前实测 |
|---|---|---|
| Recall@3 | ≥ 0.85 | 1.0000 |
| Recall@5 | ≥ 0.95 | 1.0000 |
| HitRate@3 | ≥ 0.95 | 1.0000 |
| MRR | ≥ 0.80 | 1.0000 |

新增单测（全部 JUnit5 + AssertJ，中文 `@DisplayName`，纯单测不连真实模型/ES/Redis）：
`EvidenceGateTest`、`AnswerJudgeServiceTest`、`KnowledgeSnapshotStoreTest`、
`KnowledgeVersionManagerTest`、`RuntimeKnowledgeVectorIndexDegradationTest`、
`SyntheticKnowledgeCapacityTest`，以及默认跳过的真实 ES 集成测试 `ElasticsearchKnowledgeStoreTest`。

## 12. 变更记录

- **2026-12-09**：首次实跑离线基线并落盘。
- **2026-12-12**：接入真实 embedding 评测（Key 门控）与拒答率/幻觉率三分类评测。
- **2026-12-18**：同步按票退票、同价改签、转赠限制与实名核销规则；评测集 35→41 题。
- **2026-12-20**：知识库扩充到 103 个真实片段；真实 embedding 切换为 Ollama `qwen3-embedding:0.6b`（1024 维）；
  新增检索门槛 + 生成后三态模型裁判（流式先缓冲后校验、fail-closed）；门槛在 41+5+3 题上校准；
  真实 DeepSeek 44 题端到端复跑：拒答率 1.0、误拒率 0.0、幻觉率 0.0；补齐 ES/Redis 降级与 1500 条合成容量测试。
