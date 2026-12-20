# RAG 本地 Cross-Encoder 精排（bge-reranker-base ONNX）

本文记录 RAG 默认精排链路、模型下载/校验、启动日志与真实模型回归。模型文件体积大且不提交仓库；
对应代码位于 `ticket-services/ticket-agent-service/src/main/java/com/ticket/agent/infrastructure/rag/`，
下载脚本为 [`tools/rag/download_reranker_model.py`](../tools/rag/download_reranker_model.py)。
评测数字与当前主口径见 [ai-eval.md](ai-eval.md)。

## 1. 默认链路与回退口径

默认开启 cross-encoder（`ticket.ai.rag.cross-encoder.enabled=true`）：

- **生产默认（ES 可用）**：`ES BM25 + ES dense_vector kNN` 召回 → RRF 融合 → 本地 cross-encoder 精排 → topK。
- **无 ES / ES 不可用**：关键词走内存 BM25，向量走 classpath 内存索引或 Redis 快照加载的内存向量索引，
  RRF 融合后仍走 cross-encoder（即内存 + CE）；ES 未配置、索引未发布或调用异常都不会阻止 CE 精排。
- **小语料显式内存模式**：`RAG_RETRIEVAL_MODE=memory` 时不访问 ES，直接使用内存 BM25 + 内存向量 + CE；
  默认 `es` 保持生产 ES 主链路，避免按语料大小自动切换造成行为漂移。
- **图外降级**：`rag.version=1`、向量索引未就绪、向量召回为空或查询向量化失败时返回关键词结果，
  该路径不进入精排；生成后证据门槛仍使用启发式重排分，cross-encoder 只改变候选顺序。

以下情况自动回退启发式排序（覆盖率 + 标题命中 + 向量相似度加权），不抛异常、不阻止启动：

1. `RAG_CROSS_ENCODER_ENABLED=false`；
2. `model-path` 或 `tokenizer-path` 为空；
3. 模型或 tokenizer 文件不存在/不可读；
4. ONNX 会话、模型签名、tokenizer 或原生依赖加载失败；
5. 单次推理抛异常，或返回分数数量与候选数不一致（仅该次请求回退）。

## 2. 模型文件与 SHA-256

模型来源：[`onnx-community/bge-reranker-base-ONNX`](https://huggingface.co/onnx-community/bge-reranker-base-ONNX)
（上游 BAAI `bge-reranker-base`，MIT 许可）。默认目录为
`${user.home}/.ticket-models/bge-reranker-base`（Windows 即 `C:\Users\<用户>\.ticket-models\bge-reranker-base`）。

| 相对路径 | 大小（字节） | SHA-256 | 说明 |
|---|---:|---|---|
| `onnx/model_quantized.onnx` | 279252659 | `46A1BB4CF46FF1E300D27589D620141FBF04FC0EAF8E7BB6DEA5E044475FF387` | 必需，量化 ONNX 模型 |
| `tokenizer.json` | 17082798 | `14917DD757B81BC44D4AF6B028367351702656670C1954E055DABDFCF21593CF` | 必需，HuggingFace tokenizer |
| `tokenizer_config.json` | - | `8F0E65F245D8E127FB2796272E044E0764601B02237F2089B03B24EA317398C4` | 可选，提供 XLM-R `<pad>` 等配置 |
| `config.json` | - | `E019267CBD01FFFF9E3994D735B8B7784B95610C5696E66FE4DEBAB9E3B5FF27` | 可选，上游模型配置 |
| `quantize_config.json` | - | `9B60B5877B9A1687B5CDDBC06124A974CB7536AF9DBF5295279BF73C3823170C` | 可选，量化配置 |

下载地址前缀：`https://huggingface.co/onnx-community/bge-reranker-base-ONNX/resolve/main/`。
`tokenizer_config.json` 存在时 `OnnxCrossEncoderReranker` 会自动读取；缺失时仍可加载，但批量 padding
可能受 tokenizer 默认 pad id 影响，建议一并下载。

## 3. 配置项

`ticket-services/ticket-agent-service/src/main/resources/application.yml` 默认值（可用环境变量覆盖）：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `RAG_CROSS_ENCODER_ENABLED` | `true` | 关闭后直接使用启发式重排 |
| `RAG_CROSS_ENCODER_MODEL_PATH` | `${user.home}/.ticket-models/bge-reranker-base/onnx/model_quantized.onnx` | ONNX 模型文件 |
| `RAG_CROSS_ENCODER_TOKENIZER_PATH` | `${user.home}/.ticket-models/bge-reranker-base/tokenizer.json` | tokenizer 文件 |
| `RAG_CROSS_ENCODER_MAX_LENGTH` | `512` | query+document 最大 token 数 |
| `RAG_CROSS_ENCODER_THREAD_COUNT` | `1` | ONNX Runtime 推理线程数 |
| `RAG_CROSS_ENCODER_MAX_CANDIDATES` | `10` | 最多送入 CE 的启发式候选数 |

`AgentAiProperties.CrossEncoderSpec` 的 Java 默认值与环境变量/YAML 默认值保持一致（同样指向用户目录模型）。
跨平台注意：环境变量覆盖路径时不要依赖 shell 的 `~`，请使用绝对路径
（如 `C:\Users\me\.ticket-models\...` 或 `/home/me/.ticket-models/...`）；YAML 默认值里的 `${user.home}` 由 Spring 解析。

## 4. 下载与校验脚本

脚本只使用 Python 标准库，支持 Windows / Linux / macOS：

```powershell
# Windows PowerShell（也可用 py -3 代替 python）
python tools\rag\download_reranker_model.py
python tools\rag\download_reranker_model.py --verify-only
python tools\rag\download_reranker_model.py --target D:\models\bge-reranker-base
```

```bash
# Ubuntu / macOS
python3 tools/rag/download_reranker_model.py
python3 tools/rag/download_reranker_model.py --verify-only
python3 tools/rag/download_reranker_model.py --target /data/models/bge-reranker-base
```

行为约定：

- 默认下载到 `~/.ticket-models/bge-reranker-base`；设置了 `TICKET_RERANKER_MODEL_DIR` 时以该目录为默认目标，
  `--target` 优先级最高；
- 已存在文件跳过下载，但仍校验大小（如有声明）与 SHA-256；校验失败不会覆盖，需删除后重跑；
- `--verify-only` 不联网，校验必需文件与已安装的可选文件；缺少可选文件只提示，不判失败；
- 下载先写 `.part` 临时文件，校验通过后原子替换；网络错误自动重试 3 次；
- 缺必需文件、下载失败或任一已存在/已下载文件校验失败均退出非零，并输出中文处理提示；
- 脚本不读取、不打印任何密钥。

## 5. 启动日志与健康检查口径

`HybridRetriever` 在构造时（Spring 启动阶段）加载 cross-encoder，日志位于 `com.ticket.agent.infrastructure.rag.HybridRetriever`：

- **成功**：`INFO` 输出 `cross-encoder 模型加载成功，RAG 精排已启用：model=...，tokenizer=...，maxLength=...，threads=...`；
- **配置为空**：`WARN` 输出 `cross-encoder 已启用但模型路径为空，已降级为启发式重排（服务可正常启动）...`；
- **文件缺失/加载失败**：`WARN` 输出 `cross-encoder 加载失败，已降级为启发式重排（服务可正常启动）：model=...，tokenizer=...，原因：...`；
- **单次推理失败**：`WARN` 输出 `cross-encoder 重排失败，回退启发式重排: ...`，该次检索仍返回启发式排序结果。

健康检查口径：

- `/actuator/health` 返回 `UP` 表示服务与基础组件可用；**CE 缺失/降级属于非致命降级，不会让 health 变 DOWN**，
  也不应被当作启动失败；
- 运行状态以管理端 `GET /api/agent/observability/rag` 为准：返回 `rerankerEnabled`、**实际 `rerankerActive`**、
  模型/Tokenizer 路径、`activeIndexName`、`indexMappingVersion` 与 `esIndexReady`；
- Micrometer gauge `rag.reranker.active`（1=真实启用，0=回退启发式）与 `rag.reranker.enabled`（配置开关）可直接接入看板；
- 启动日志同时输出 CE 加载/降级 WARN；若 ES 已配置但 active 版本的 `-cjk` 索引不存在，应用启动后会输出
  `active 知识版本 ES 索引不存在，请执行管理端重建索引` 的 WARN，提示 reindex；
- 部署后可用脚本 `--verify-only` 校验本机模型文件，或执行第 6 节的真实模型测试进一步确认推理可用。

```powershell
Invoke-RestMethod http://localhost:8086/actuator/health
Invoke-RestMethod http://localhost:8086/api/agent/observability/rag
# 启动日志检索：cross-encoder 模型加载成功 / cross-encoder 加载失败
```

## 6. 真实 reranker 与真实检索复现

### 6.1 真实模型单测

先下载并校验模型，再运行：

```powershell
python tools\rag\download_reranker_model.py --verify-only
mvn -B -ntp -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=OnnxCrossEncoderRerankerRealModelTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

模型目录优先取系统属性 `-Dticket.reranker.model-dir=...`，其次 `TICKET_RERANKER_MODEL_DIR`，
最后回退 `${user.home}/.ticket-models/bge-reranker-base`。测试缺少模型时会通过 JUnit assumption 跳过，
因此“BUILD SUCCESS”不等于跑了真实模型，需确认 surefire 输出包含 `[reranker-real]`。
该测试验证中文相关文档分数高于无关文档、批量与单条分数一致，并打印加载/单条/批量耗时。

### 6.2 真实 ES + 内存检索 CE 对照

`RagModesEvalTest` 需要临时 ES 集群（可用 `docker/docker-compose.yml` 的 3 节点 ES，默认端口
`127.0.0.1:9200/9201/9202`）以及本机已校验模型；embedding 可用本机 Ollama，也可用本地哈希。
未设置 `TICKET_ES_IT=true` 时整条用例跳过：

```powershell
$env:TICKET_ES_IT = 'true'
$env:ELASTICSEARCH_URIS = 'http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202'
# 可选：真实 Ollama embedding（不设置时使用 local hash，仍可对照 CE）
$env:TICKET_AI_EMBEDDING_BASE_URL = 'http://127.0.0.1:11434/v1'
$env:TICKET_AI_EMBEDDING_API_KEY = 'ollama'
$env:TICKET_AI_EMBEDDING_MODEL = 'qwen3-embedding:0.6b'
$env:TICKET_AI_EMBEDDING_PROVIDER = 'ollama'
mvn -B -ntp -pl ticket-services/ticket-agent-service -am test `
    "-Dtest=RagModesEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"
```

输出文件为 `ticket-services/ticket-agent-service/target/rag-modes-openai.json`（真实 embedding）
或 `target/rag-modes-local-hash.json`（本地哈希）；模型缺失时只跑无 CE 的 `memory` / `es-bm25-knn` 两条链路，
存在模型时追加 `memory-cross-encoder` / `es-bm25-knn-cross-encoder`。该评测不调用真实 chat/DeepSeek。

离线回归（不需要模型/ES/Redis）：

```powershell
mvn -o -B -pl ticket-services/ticket-agent-service -am test
```

为保持历史基线口径，离线评测夹具 `RagEvalFixtures` 与 `RagModesEvalTest` 的基础链路显式关闭 CE；
真实 CE 对照由 `RagModesEvalTest` 显式加载，配置默认值回归与缺模型降级由 `CrossEncoderDefaultsTest` 覆盖。

## 7. CI 任务说明

`.github/workflows/ci.yml` 新增 `reranker` job（显示名 `reranker-real-model`），随现有工作流在
`push`（`master`/`main`）、`pull_request` 与 `workflow_dispatch` 触发，不依赖 DeepSeek/真实 embedding 端到端评测：

1. 安装 JDK 21（Maven 缓存）与 Python 3.12；
2. 使用 `actions/cache` 缓存 `~/.ticket-models`，缓存 key 为
   `${{ runner.os }}-ticket-reranker-bge-base-v1-<下载脚本哈希>`；
3. 执行 `python tools/rag/download_reranker_model.py`：缓存命中时跳过下载但仍校验 SHA-256，未命中则首次下载；
4. 执行
   `mvn -B -ntp -pl ticket-services/ticket-agent-service -am test -Dtest=OnnxCrossEncoderRerankerRealModelTest -Dsurefire.failIfNoSpecifiedTests=false`；
5. 无论成败上传 `reranker-surefire-reports`。

job 超时为 40 分钟。首次无缓存需下载约 283 MiB 模型/tokenizer（约 2.96 亿字节），速度取决于 GitHub runner 到 HuggingFace 的网络；
缓存命中后仅剩校验与 Maven 构建耗时。现有 `verify` / `integration` / `frontend` job 的行为与触发条件不变，
普通 `verify` job 仍跑离线单测，不要求本机有模型。

## 8. 已知限制与风险

- **默认开启对无模型环境**：启动会输出一次降级 `WARN` 并使用启发式排序，功能不受影响；若希望完全静默可用
  `RAG_CROSS_ENCODER_ENABLED=false`，但生产默认应保持开启并预置模型。
- **真实模型测试门控**：`OnnxCrossEncoderRerankerRealModelTest` 在模型缺失时跳过而非失败，因此必须像 CI 一样
  先执行下载/校验脚本，不能只凭 `BUILD SUCCESS` 判断真实模型已回归。
- **首次下载与网络**：CI 首次下载约 283 MiB，可能耗时较长或受 HuggingFace 网络可达性影响；缓存路径为
  runner 用户目录 `~/.ticket-models`，更改脚本会改变缓存 key 触发重新下载。
- **延迟**：CE 只对启发式前 `max-candidates`（默认 10）个候选做逐对推理，默认单线程；高并发下会增加首包检索耗时，
  可按机器核数调整 `RAG_CROSS_ENCODER_THREAD_COUNT`，或降低候选数。
- **CE 不改变门槛量纲**：推理分数不写回 `RetrievedChunk.score`，证据门槛仍按启发式分与向量相似度判断；
  仅调排序不等价于重新校准拒答阈值。
- **关键词降级不经过 CE**：embedding/向量索引不可用而退化为纯关键词路径时，精排不参与，结果与关闭 CE 时一致。
- **模型文件不提交仓库**：受 Git 忽略/仓库外管理约束；模型更新必须同步更新脚本中的 SHA-256 与本文档表格。

## 9. 部署 checklist（AI/RAG 升级）

1. 按 `tools/rag/download_reranker_model.py` 下载并校验模型；确认 `--verify-only` 返回 0（或在配置中明确
   `RAG_CROSS_ENCODER_ENABLED=false` 接受启发式回退）。
2. 执行 SQL 迁移（含 `sql/migrations/20261220-agent-feedback.sql` 等当前版本迁移）；确认 `docker/.env`
   中的模型路径/ES 地址与目标环境一致，密钥只通过环境变量或未跟踪文件注入。
3. 将已发布的 active 知识版本重建到当前 `-cjk` 索引：
   `POST /api/agent/admin/knowledge/versions/{versionId}/reindex?reembed=false`；旧 ES 索引不会静默复用。
4. 重启/滚动更新 `ticket-agent-service`，检查启动日志是否出现 CE 成功加载或预期的降级 WARN，
   以及是否出现 active 索引缺失 WARN。
5. 调用 `GET /api/agent/observability/rag`：确认 `rerankerActive=true`、`esIndexReady=true`，
   且 `indexMappingVersion="cjk"`；再检查 `/actuator/health` 仍为 `UP`。
6. 用 `OnnxCrossEncoderRerankerRealModelTest` 或一次真实 RAG 检索确认精排可用；如业务要求声明端到端指标，
   按 `docs/ai-eval.md` 重新跑 `TICKET_AI_EVAL` 评测，不要把单次模型输出当成稳定保证。
- **文档口径**：`README.md` 与 `docs/ai-eval.md` 已与本页对齐（默认开启、缺模型告警并回退启发式）；旧“默认关闭”仅作为历史记录保留，不再代表当前实现。
