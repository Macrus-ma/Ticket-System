# 03 · AI 助手技术摘要（≤80 行）

- 对象：AI 助手模块（Spring Boot 3.5.0 + **Spring AI 1.0.0**，Java 17）；3 个模块：core-service `6089`、mcp-log `8085`、mcp-metrics `8086`。
- 下游：票务主系统 `6085`、前端 `5173`、Ollama `11434`、ES `9200`、Prometheus `9090`。
- 详细规格：`docs/spec/03-ai.md`；可执行 DDL+种子：`docs/spec/sql/ai.sql`。

## 三个助手能力
| 助手 | 接口 | Client/模型 | 技术能力 |
|---|---|---|---|
| 贴心助手 `/ticket-ai` | `/program/chat` | assistantChatClient / deepseek-chat | 本地 Function Calling（推荐/查询/详情/票档/下单）+ 会话记忆 + 可观测 |
| 规则助手 `/ticket-rag` | `/program/rag` | markdownChatClient / qwen-max-latest(百炼) | RAG：Markdown 知识库 → embedding → QuestionAnswerAdvisor（v1）或 hybrid search+rerank（v2） |
| 运维助手 `/ticket-analysis` | `/program/chat/mcp` | analysisChatClient / deepseek-chat | MCP 工具：ES 日志查询 + Prometheus 指标查询 |
| 可观测页 `/ai-observability` | `/ai/enhance/observability/*` | — | Token/费用/延迟统计、按会话/类型汇总、最近 trace |

## 工具清单
- 本地 `@Tool`（AiProgram）：`selectProgramRecommendList`(地区/类型→ES)、`selectProgramList`(城市/艺人/时间→ES)、`detail`、`selectTicketCategory`（后两者实现相同：ES→主系统详情→票档）、`createOrder`（详情+用户+购票人+下单，返回订单号）。
- 均以 `@ToolParam` 描述入参；下游 HTTP 带 `no_verify: true`、20s 超时、code=0 判定成功。

## RAG 流程（关键参数）
1. 启动时 `MarkdownLoader` 扫 `datum/*.md`（2 个文件），水平线分块 + 超 1000 字符片段再切 `TokenTextSplitter(400,50,5,10000,true)`，元数据 name/label/keywords/source=official_faq。
2. 向量化：百炼 `text-embedding-v3`，1024 维；向量库 **SimpleVectorStore（内存）**——不是 Redis/ES/pgvector，重启重建。
3. v1（默认，`rag.version=1`）：`QuestionAnswerAdvisor` threshold 0.3 / topK 8。
4. v2：Controller 手工 `hybridSearch(prompt,10,true)`——向量 threshold 0.2/topK 10 + 关键词 contains 检索，RRF(k=60) 融合，关键词覆盖率 rerank；再拼 context 交给模型。
5. 无 rerank 模型、无 metadata 过滤；`QueryRewriteAdvisor` 改写结果被丢弃（空操作），`QueryRewriter` 组件无调用点。

## MCP 工具
- log-service（8085，SSE `/sse`+`/mcp/message`，ES `ticket-logs-*`）：`getServiceList`、`searchLogsByKeyword`、`getLogsByTraceId`、`getLatestLogs`、`getErrorLogs`、`getWarnLogs`、`getLogStatistics`、`searchLogsByClass`。
- metrics-service（8086，同传输，Prometheus）：`getMetricsServiceList`、`getJvmMemory`、`getGcMetrics`、`getThreadMetrics`、`getCpuMetrics`、`getServiceHealthOverview`、`getAllServicesHealth`。
- 统一返回 `{success,message,data}`；客户端 `spring-ai-starter-mcp-client` + `SyncMcpToolCallbackProvider` 挂到 analysisChatClient；YAML 中 stdio/SSE 连接均被注释，`mcp-servers.json` 仅演示 filesystem。

## SQL
- `d_chat_type_history`（type/chat_id/title + 时间/逻辑删除，仅主键索引，utf8mb3）。
- `d_ai_trace`（trace_id/conversation_id/model/request_type/tokens/latency/estimated_cost/输入输出截断/success + 时间/逻辑删除，idx_trace_id、idx_conversation_id、idx_create_time）。
- `SPRING_AI_CHAT_MEMORY` 由 Spring AI 自动建表（`initialize-schema: always`，platform=mariadb）；迁移 2.1 后由 Session 表取代且不共用数据。

## HTTP 接口
- 流式（GET/POST 均可，`produces=text/html`）：`/simple/chat`、`/simple/chat/mcp`（无页面用）、`/program/chat`、`/program/rag`、`/program/chat/mcp`；返回 `Flux<String>` 分块文本，**不是 SSE**（无 `text/event-stream`/`data:` 帧），前端 `getReader()+TextDecoder` 读取。
- 业务：`POST /program/search`、`POST /program/detail`（裸数组/结果体）。
- 会话：`/chat/type/history/list`、`/chat/history/message/list`（type 参数未使用）、`/chat/delete`。
- 可观测：`/ai/enhance/observability/{today,conversation,traces,stats/type}`；结构化：`POST /ai/enhance/structured/{intent,recommend}`（@RequestParam，BeanOutputConverter）。
- 统一体 `{code,message,data}`（部分接口裸数组）；CORS 全开；无全局异常处理器。

## 迁移 Spring AI 2.1.0 关键结论
- 平台：2.1 基于 **Spring Boot 4.2**；`spring-ai-advisors-vector-store` → `spring-ai-vector-store-advisor`；MCP SDK 升 1.0.x，传输实现迁入 `org.springframework.ai`。
- 记忆：`ChatMemory`/`MessageChatMemoryAdvisor`/JDBC 仓库全部弃用（3.0 移除）→ Session API：`SessionAdvisors`、`SessionService`、`spring-ai-starter-model-session-jdbc`；`SPRING_AI_CHAT_MEMORY` 数据不被新 Session 读取（需迁移）。
- 工具：`@Tool/@ToolParam` 保留；`internalToolExecutionEnabled` 移除、`ToolCallingAdvisor` 自动注册、工具解析回退默认关闭、默认上限 40/工具+150/轮；OpenAI `strict` 默认 false。
- MCP：客户端 SSE 弃用（2.0 起）→ `spring.ai.mcp.client.streamable-http`；ToolCallback 自动配置默认开启（可删手写 `SyncMcpToolCallbackProvider`）；新增 `McpToolFilter`/工具名前缀生成器（模型可见工具名可能变）；Server 也应改 Streamable HTTP。
- RAG：`TokenTextSplitter` 新增 `withChunkOverlap`；`VectorStore.upsert` 新增；建议改持久化向量库 + 显式检索链（Modular RAG），并让 Query 改写真正生效。
- 结构化输出：改 `ChatClient.entity(...)` + `StructuredOutputValidationAdvisor`；2.1 `entity()` 对被过滤响应抛 `ContentFilteredException`。
- **待验证**：2.1 自定义 Advisor 接口（`BaseAdvisor`/`CallAdvisor` 等）、`QuestionAnswerAdvisor`/`SimpleVectorStore`/`MarkdownDocumentReader` 包名与构造器、MCP Server 属性名、servlet MVC 下 `Flux<String>` 是否真实逐块 flush。

## 主要风险
- 订单工具绕过鉴权（`no_verify: true`）；可观测 Advisor 未聚合流式 → trace/Token 统计可能失真；失败调用不落库；`QueryRewriteAdvisor` 空操作；内存向量库启动即全量 embedding；会话表无唯一索引；metrics 工具用 `curl` 子进程且健康判定分支写反；明文口令占位与 `allow-bean-definition-overriding`。
