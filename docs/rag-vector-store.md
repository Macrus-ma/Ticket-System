# RAG 知识库与向量索引（ES 3 节点 + Redis 快照降级）

> 状态：2026-12-20 实现并验证。对应代码位于 `ticket-services/ticket-agent-service`，
> 设计取舍见 [ADR-0007](adr/0007-rag-knowledge-index.md)，评测数字见 [ai-eval.md](ai-eval.md)。

## 1. 目标与最终方案

- **真实 embedding**：默认接本机 Ollama `qwen3-embedding:0.6b`（OpenAI 兼容 `/v1/embeddings`，1024 维），
  也可通过环境变量切到其他 OpenAI 兼容端点；`EMBEDDING_PROVIDER=local` 时回退本地哈希向量，保证离线可用。
- **向量主检索**：3 节点 Elasticsearch 集群（Docker Compose 单机演示），每个知识版本一个独立索引，
  向量字段使用 `dense_vector`，查询走 ES kNN。Java 客户端通过多节点 URI 连接，默认节点轮询与故障摘除，
  **不引入 Nginx**。
- **语义降级**：Redis 保存当前版本的完整向量快照；ES 检索失败时读取快照加载到进程内 `SimpleVectorStore`，
  直接使用快照中预计算向量检索，不需要重新调用 embedding 服务。
- **最终降级**：Redis 也不可用或快照缺失时，向量检索返回空列表，`HybridRetriever` 退化为关键词 BM25 结果，
  规则助手仍可离线回答。
- **事实源**：MySQL 保存不可变版本（`d_knowledge_version`）、文档原文（`d_knowledge_document`）与
  片段及持久化向量（`d_knowledge_chunk`）。发布、回滚、重建索引都以 MySQL 为准。
- **规模**：正式知识库 103 个真实片段；合成测试片段 1500 条仅在测试代码中生成，不进入正式知识库与当前冻结 100 题/hard 40/AGENT 评测；历史 41 题基线见 `docs/ai-eval.md` 历史章节。

## 2. 表结构

初始化脚本：`sql/05_ticket_agent.sql`；存量库迁移：`sql/migrations/20261220-agent-knowledge.sql`。

| 表 | 关键字段 | 说明 |
|---|---|---|
| `d_knowledge_version` | `version_no`、`status`（DRAFT/ACTIVE/RETIRED）、`chunk_count`、`embedding_provider/model/dimensions`、`published_at` | 不可变版本；`ACTIVE` 全局唯一由事务保证 |
| `d_knowledge_document` | `version_id`、`doc_key`、`title`、`content` | 版本内原始 Markdown 文档 |
| `d_knowledge_chunk` | `version_id`、`document_id`、`chunk_index`、`title`、`content`、`keywords`、`source`、`content_hash`、`embedding` | 片段正文与持久化向量（逗号分隔浮点数） |

`sql/07_grants.sql` 已有 `GRANT ALL ON ticket_agent.*`，新增表无需额外授权。

## 3. 版本管理与一致生效

### 3.1 管理端接口（ADMIN）

前缀：`/api/agent/admin/knowledge`（网关转发到 Agent 服务 `/agent/admin/knowledge`）。

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/status` | 当前 active 版本、版本总数、ES 是否配置、索引前缀 |
| GET | `/versions` | 版本列表（按版本号倒序，带 active 标记） |
| POST | `/versions` | 创建草稿：`documents` 为空时从 classpath 默认知识库导入初版；否则上传文档内容（`docKey/title/content`） |
| POST | `/versions/{id}/publish` | 向量化 → 写 ES/Redis → 事务内原子切换 active |
| POST | `/versions/{id}/rollback` | 复用 MySQL 已持久化向量与已存在 ES 索引，切回历史版本并刷新 Redis 快照 |
| POST | `/versions/{id}/reindex?reembed=false` | 重建 ES 索引与 Redis 快照；`reembed=true` 时按当前 embedding 配置重新向量化 |

接口均要求 ADMIN 角色（`UserContext.requireAdmin()`），Swagger 标签为「AI 助手-知识库管理」。

### 3.2 发布/回滚流程

**发布**：

1. 校验目标为 `DRAFT` 且片段非空；
2. 调 `EmbeddingModel.embed(List<String>)` 向量化全部片段，维度以实际返回为准；
3. 先按版本元数据写 ES 索引（`{prefix}-v{versionNo}-cjk`，映射版本 `cjk`）与 Redis 快照（best-effort，返回降级警告）；
4. 在 `KnowledgeActivationService.activate` 事务内回填片段向量与版本元数据、将旧 ACTIVE 置 RETIRED、目标置 ACTIVE；
5. 本实例立即 `forceRefresh()`；其他实例靠短轮询自动切换。

ES/Redis 写失败不阻止数据库切换，接口返回 `warnings`，运行时按 ES → Redis → 关键词自动降级；
可通过「重建索引」补齐外部索引。

**回滚**：

- 校验目标非 DRAFT；目标已 ACTIVE 时为幂等 no-op。
- 若目标版本元数据维度与全部片段向量完整，直接复用，**不重新调用 embedding**；
- 写索引时若目标 ES 索引已存在则标记 `esReused=true`，不重建；Redis 快照按持久化向量刷新 TTL；
- 事务内切换 active。

**重建索引**：

- `reembed=false` 复用 MySQL 已存向量，重建 ES 索引（删除后按当前维度重建映射）与 Redis 快照；
- `reembed=true` 按当前 embedding 配置重新计算向量并回填 MySQL，再重建索引；
- 非 active 版本重建索引不切换 active；active 版本重建后本实例立即刷新。

### 3.3 多实例一致

不引入 Redis pub-sub/消息队列，采用 **active 版本短轮询**：

- `KnowledgeVersionManager` 每次检索最多每隔 `ticket.ai.knowledge.version-poll-interval-ms`（默认 2000ms）
  回源一次 MySQL `ACTIVE` 版本指针；
- 版本变化时加载该版本片段，原子替换 `KnowledgeBase` 关键词索引，并切换向量检索使用的 ES 索引名/版本维度；
- 发布/回滚事务提交后，其他实例最迟一个轮询周期自动生效，无需重启；
- MySQL 短暂不可用时保留上一次有效版本；启动时没有已发布版本则使用 classpath 默认知识库（向后兼容）。

## 4. 检索与降级链路

```
HybridRetriever
  ├─ 关键词路：KnowledgeBase（当前 active 版本片段，BM25 简化打分）
  └─ 向量路：RuntimeKnowledgeVectorIndex
       1. ES dense_vector kNN（多节点客户端）
       2. ES 失败 → Redis 当前版本快照 → 内存 SimpleVectorStore（预计算向量）
       3. Redis 不可用/快照缺失/维度不一致 → 空结果 → 退化为关键词
  → RRF 融合 → 覆盖率/标题/向量重排 → 证据门槛 → 生成 → 模型裁判
```

- **多节点 ES**：`ticket.ai.knowledge.elasticsearch-uris` 支持逗号分隔多地址，
  客户端使用 Apache HttpClient 5 异步传输并配置连接/响应超时（默认 3000ms），
  节点故障自动摘除与重试，避免单节点故障拖慢聊天。
- **索引映射**：`title/keywords/source` 为 `text/keyword`，`content` 为 `text`，
  `embedding` 为 `dense_vector`（dims 以发布时向量长度为准，similarity=cosine，开启 index）。
- **快照格式**：`KnowledgeSnapshot`（versionId/versionNo/provider/model/dimensions/chunks[]），
  Redis key 为 `ticket:agent:knowledge:snapshot:{versionId}`，默认 TTL 30 天，发布/回滚/重建刷新。
  内存降级加载时按 `versionId:dimensions:embeddingModel` 缓存 `SimpleVectorStore`，避免重复反序列化。
- **classpath 回退**：尚未发布任何版本时，向量检索对 classpath 片段懒构建进程内 SimpleVectorStore，
  保留原有开箱即用体验；若 embedding 服务不可用则关键词降级。

## 5. Docker Compose 3 节点 ES

`docker/docker-compose.yml` 中：

| 服务名（容器内 DNS） | 容器名 | 宿主机端口 | node.name |
|---|---|---|---|
| `elasticsearch` | `ticket-es01` | 127.0.0.1:9200 | es01 |
| `elasticsearch-2` | `ticket-es02` | 127.0.0.1:9201 | es02 |
| `elasticsearch-3` | `ticket-es03` | 127.0.0.1:9202 | es03 |

- 共同 `cluster.name=ticket-es`，`discovery.seed_hosts=elasticsearch,elasticsearch-2,elasticsearch-3`，
  `cluster.initial_master_nodes=es01,es02,es03`，关闭 security，JVM 各 384m。
- 保留服务名 `elasticsearch` 作为节点 1，`program-service` 原有 `http://elasticsearch:9200` 访问不受影响。
- `agent-service` 默认注入：
  `ELASTICSEARCH_URIS=http://elasticsearch:9200,http://elasticsearch-2:9200,http://elasticsearch-3:9200`，
  `EMBEDDING_BASE_URL=http://host.docker.internal:11434/v1`（容器内不能访问宿主机 localhost）。
- 本机直接运行服务时使用 `http://127.0.0.1:9200,http://127.0.0.1:9201,http://127.0.0.1:9202`；
  未配置 ES 时服务正常启动，检索走 Redis 快照/关键词降级。
- 已有旧单节点 ES 数据卷切换为 3 节点编排时，cluster/node 配置变化，生产需先做快照或滚动迁移；
  演示数据可重建卷后由管理端重新发布/重建知识库索引。本次验收未重启已有单节点容器，
  而是用同配置临时 3 节点集群验证了集群连接与故障摘除。

## 6. 配置项

`ticket-services/ticket-agent-service/src/main/resources/application.yml` 与
`docker/nacos/config/ticket-agent-service.yml` 均提供同名默认值，可用环境变量覆盖：

| 环境变量 | 默认值 | 说明 |
|---|---|---|
| `EMBEDDING_PROVIDER` | `openai` | `openai`/`ollama`/`local` |
| `EMBEDDING_BASE_URL` | `http://localhost:11434/v1` | OpenAI 兼容端点（Ollama 需带 `/v1`） |
| `EMBEDDING_MODEL` | `qwen3-embedding:0.6b` | 向量模型 |
| `EMBEDDING_DIMENSIONS` | `1024` | 仅本地哈希使用；真实模型维度以返回为准 |
| `EMBEDDING_API_KEY` | 空 | Ollama 可不填；远程端点从环境变量注入 |
| `ELASTICSEARCH_URIS` | 空（本机） | 逗号分隔多节点；Compose 内默认 3 节点 |
| `ELASTICSEARCH_USERNAME/PASSWORD` | 空 | 开启安全认证时使用 |
| `ELASTICSEARCH_TIMEOUT_MS` | `3000` | 单次请求超时 |
| `RAG_ES_INDEX_PREFIX` | `ticket-knowledge` | 索引名 `{prefix}-v{versionNo}-cjk`（旧索引不复用，需 reindex） |
| `RAG_RETRIEVAL_MODE` | `es` | `es`：ES 可用时优先 ES、异常回退内存/快照；`memory`：小语料/单实例显式走内存 BM25 + 内存向量，不访问 ES |
| `RAG_KNOWLEDGE_VERSION_POLL_MS` | `2000` | active 版本轮询间隔 |
| `RAG_SNAPSHOT_TTL_DAYS` | `30` | Redis 快照 TTL |
| `RAG_GUARD_*` / `ANSWER_JUDGE_*` | 见 `docker/.env.example` | 拒答门槛与裁判配置 |

## 7. 管理页面

- 组件：`frontend/src/views/AgentKnowledge.vue`
- API：`frontend/src/api/agentKnowledge.js`（`/agent/admin/knowledge/...`）
- 功能：运行状态、从 classpath/上传 Markdown 创建草稿、版本列表、发布、回滚、重建索引/重新向量化。
- **尚未接入路由与导航**：主代理需要把该页面挂到 ADMIN 路由（建议 `/admin/knowledge`，`meta.requiresAdmin=true`）
  并在 `App.vue` 导航中增加管理员入口；本文件不改 `router/index.js`、`App.vue`、`api/agent.js`。

## 8. 验证记录（2026-12-20）

- 普通单测：`mvn -o -B -pl ticket-services/ticket-agent-service -am test` 通过；
  新增 `EvidenceGateTest`、`AnswerJudgeServiceTest`、`KnowledgeSnapshotStoreTest`、
  `KnowledgeVersionManagerTest`、`RuntimeKnowledgeVectorIndexDegradationTest`、
  `SyntheticKnowledgeCapacityTest` 等。
- 真实 ES 3 节点（临时 `docker run` 集群，端口 9211-9213）：
  `TICKET_ES_IT=true` 下 1500 条 128 维合成片段建索引 + kNN 检索通过；
  停掉 1 个节点后（2/3 存活）重跑通过。
- 真实 embedding/chat 评测与容量数据见 [ai-eval.md](ai-eval.md)。
