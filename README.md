# Ticket-System

**演出票务后端 + AI Agent。提供可复现的压测/故障演练工具与当前口径的 AI 评测基线：ES BM25+kNN（cjk）+ cross-encoder、冻结 100 题检索、146 题门槛校准、hard 40 端到端与统一 AGENT 40 场景真实模型回归。**

[快速开始](#快速开始) · [压测实测](docs/performance.md) · [故障演练](docs/chaos.md) · [AI 评测基线](docs/ai-eval.md) · [RAG 精排](docs/rag-reranker.md) · [CI 检查](https://github.com/Macrus-ma/Ticket-System/actions/workflows/ci.yml)

> 架构演进：2026-12-19 先把 12 个部署单元收敛为 8 个（交易核心合并、外围服务归并、移除了只服务内部桥接的 Kafka/Outbox），
> 决策与取舍见 [ADR-0003](docs/adr/0003-service-consolidation.md)；随后新增独立通知中心 `ticket-notification-service`，当前为 **9 个部署单元**。
> 通知中心用 RabbitMQ + 通知 Outbox 解耦出票/退款/改签的用户通知，不恢复旧的 Kafka 内部桥接，见 [ADR-0004](docs/adr/0004-notification-center.md)。

## 架构概览

```mermaid
flowchart LR
    UI["Vue 3 前端"] --> Gateway["统一网关 ticket-gateway"]

    Gateway --> User["用户 ticket-user-service<br/>账号/登录/购票人/地区/渠道"]
    Gateway --> Program["节目 ticket-program-service<br/>节目/场次/票档/库存/ES"]
    Gateway --> Trade["交易核心 ticket-trade-service<br/>准入/限购风控/订单/出票/退改/核销"]
    Gateway --> Pay["支付 ticket-pay-service<br/>支付单/退款/渠道对账/Mock 与支付宝沙箱渠道"]
    Gateway --> Agent["AI 助手 ticket-agent-service<br/>Function Calling / RAG / 内置 MCP"]
    Gateway --> Admin["运维台 ticket-admin-service<br/>监控中心 / 限流规则"]
Gateway --> Notification["通知中心 ticket-notification-service<br/>站内信 / 邮件短信 / SSE / 死信、投递与审计运维"]

    Trade -->|"购票人校验"| User
    Trade -->|"库存预占/释放/确认"| Program
    Trade -->|"创建支付单/退款"| Pay
    Pay -->|"支付/退款回写"| Trade
    Agent -->|"查票/购票/查单"| Program
    Agent -->|"查票/购票/查单"| Trade
    Agent -->|"用户信息"| User
    Agent -->|"规则检索"| RAG["RAG 知识库"]
    Agent -->|"日志与指标"| MCP["内置 MCP 工具 /mcp"]
    Trade -->|"通知事件 Outbox"| RabbitMQ[("RabbitMQ 4")]
    RabbitMQ -->|"ticket.notification"| Notification

    User & Program & Trade & Pay & Agent & Notification --> MySQL[("MySQL")]
    User & Program & Trade & Pay & Agent & Admin & Notification --> Redis[("Redis")]
    Program --> ES[("Elasticsearch")]
    User & Program & Trade & Pay & Agent & Admin & Notification --> Eureka["Eureka 服务发现"]
    User & Program & Trade & Pay & Agent & Admin & Notification --> Nacos["Nacos 配置中心"]
```

## 技术栈

| 组件 | 版本 |
|---|---|
| JDK | 21 (LTS) |
| Spring Boot | 4.2.0 |
| Spring Cloud | 2026.0.0 |
| Spring AI | 2.1.0 |
| MyBatis-Plus | 3.5.19（Spring Boot 4 starter） |
| MySQL / Redis | 8.4 / 7.4 |
| Elasticsearch | 9.4.9（服务端）/ 9.5.6（Java Client，Boot 4.2 BOM 管理） |
| 服务发现 | Eureka（Spring Cloud Netflix） |
| 注册与配置 | Nacos 2.5.2 配置中心（`spring.config.import=nacos:` + 热更新，见 [ADR-0002](docs/adr/0002-nacos-config-center.md)）；服务发现仍用 Eureka（与 Nacos 的分工见 [ADR-0003](docs/adr/0003-service-consolidation.md)） |
| 分库分表 | ShardingSphere-JDBC 5.5.3（订单 2 库 × 4 表、支付 2 库 × 2 表；票务单表与订单分片表共用 `ticket_order_0/1` 数据源） |
| 向量检索 | ES 3 节点 dense_vector kNN（多节点客户端）+ Redis 快照降级 + 内存 `SimpleVectorStore`；Embedding 支持 Ollama `qwen3-embedding:0.6b`（1024 维）与本地哈希离线降级 |
| 网关 | Spring Cloud Gateway (WebFlux) |
| 文档 | springdoc-openapi 3.2.1 |
| 消息队列 | RabbitMQ 4（management）+ Spring AMQP | 仅通知中心使用；Boot 4.2 接入 `spring-boot-starter-rabbitmq`（经典 RabbitMQ，区别于通用 AMQP 1.0 的 `spring-boot-starter-amqp`）；原 Kafka 已移除（ADR-0003/0004） |

> 版本矩阵（已对齐）：Spring Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring AI 2.1.0。
> Cloud 2026.0.0 的 BOM 明确声明 `spring-boot.version=4.2.0`，无需关闭 `spring.cloud.compatibility-verifier`。
> 版本漂移检查见 `tools/ci/verify-matrix.ps1`，决策记录见 [版本矩阵 ADR](docs/adr/0001-version-matrix.md)。

## 架构

```
前端（frontend/ Vue 3 + Vite）
   │
   ▼
ticket-gateway :8080   JWT 鉴权 / 滑动窗口限流 / traceId / 路由（渠道验签预留）
   ├── ticket-user-service        :8091  用户、手机/邮箱登录、渠道登录、购票人、地区、渠道配置
   ├── ticket-program-service     :8083  节目、分组、场次、票档、库存、Elasticsearch 搜索
   ├── ticket-trade-service       :8084  下单准入（实名限购/风控/验证码）、订单、分库分表、出票票夹、按票退改签、实名核销
    ├── ticket-pay-service         :8085  支付单、退款、Mock/支付宝沙箱渠道、支付宝查单补偿、T+1 渠道对账
    ├── ticket-notification-service:8089  通知中心：事件消费、站内信、SMTP/Mock 邮件与 Mock 短信、SSE、死信/投递/审计与保留清理
    ├── ticket-agent-service       :8086  AI 助手（Function Calling / RAG 知识库版本管理 / 内置 MCP 工具服务 :8086/mcp）
   └── ticket-admin-service       :10082 自研监控中心（Eureka + actuator 聚合 + 告警）+ 限流规则管理
ticket-eureka-server :8761   服务发现
Nacos :8848（配置中心）    MySQL :3306    Redis :6379    RabbitMQ :5672（管理端口 :15672）    Elasticsearch :9200    Jaeger（可选链路追踪）
```

**9 个可独立部署的后端应用**：gateway、eureka、user、program、trade、notification、pay、agent、admin。
业务服务按技术层组织包，层内按业务划分。Controller 调用 Service 接口，ServiceImpl 编排业务流程并管理事务。
简单单表操作直接使用 Mapper，多表写入和批量装配交给 Repository。实体只承载数据，状态变化由服务和规则类维护。
详见 [后端开发约定](AGENTS.md) 和 [分层规范](docs/architecture/01-architecture-design.md#5-分层规范每个业务服务内部)。

### 交易核心为什么合并

- 交易核心保留 2 库 × 4 表。订单与票务分别提交本地事务，通过持久任务、业务号去重和重试衔接。
  已有库升级前请阅读[迁移、回滚与故障处理](docs/adr/0005-trade-consistency.md)。
- 保留 `program`（节目/库存/ES 读多写少、独立伸缩）与 `pay`（支付渠道外部异步边界、独立分库分表）两个真实远程边界：
  库存预占/释放/确认、支付单/退款仍走远程调用，对应补偿任务与三方对账继续保留。
- 对外 HTTP API 与前端路径、字段、行为不变；网关把 `/api/order/**`、`/api/ticket/**` 都路由到 `ticket-trade-service`。

通知中心不并入交易核心：发送邮件/短信、维护未读连接、重放死信都属于用户可见的外部副作用。
交易只在成功事务内向 `d_trade_notification_outbox` 写一条事件，不让 RabbitMQ 或渠道的延迟进入支付/出票/退款/改签事务；
通知服务拥有独立库、独立部署与独立扩容能力（ADR-0004）。

## 功能

### 票务

- 用户：注册（手机号需图形验证码；邮箱注册当前不强制验证码）、登录（JWT + 失败锁定，支持手机号或邮箱；浏览器走 `browser-login` 的 HttpOnly Cookie，脚本用 `/login` 返回的 Bearer token）、渠道登录（`channelCode` 校验渠道可用）、退出、个人资料、购票人管理（证件号 AES-GCM 加密）
- 基础数据：地区树、渠道配置（签名公钥/密钥）随用户服务提供，接口路径 `/api/base-data/**` 保持不变
- 节目：城市/分类/关键字分页检索、详情、票档、管理端上下架；节目分组与演出场次（一个节目多场演出，后端接口支持维护；当前前端管理页暂无场次维护入口，票档在编辑页只读）
- 渠道验签（预留）：网关已实现 `/api/open/**` 的 `X-Channel-Code/X-Timestamp/X-Nonce/X-Sign`（SHA256withRSA）验签、时间窗与 nonce 防重放，渠道公钥由用户服务维护并缓存到 Redis Hash（`ticket:basedata:channel`）。当前仓库未发现 `/api/open/**` 的控制器或网关路由，开放 API 尚未落地，仅过滤器与单测可用
- 搜索：Elasticsearch 9.4.9 中文检索（cjk 分词）优先，索引启动自动重建、管理端实时同步，ES 故障自动降级 MySQL
- 缓存治理：节目 ID 布隆过滤器 + 空值缓存防穿透，本地单飞回源防击穿，详情 TTL 随机抖动防雪崩；节目详情/票档 Caffeine L1 + Redis L2，管理端写库后 Redis Pub/Sub 广播让各实例清本机 L1
- 分布式锁：节目编辑和上下架等流程使用 `@DistributedLock`。下单、库存和支付状态流转通过数据库事务、唯一键及条件更新并发控制。
- 网关限流：滑动窗口（Redis ZSET + Lua）替代固定窗口，规则化配置（路径 → 维度/限额/窗口），支持用户/IP/AUTO 维度、`Retry-After` 响应头与命中指标；规则由 `ticket-admin-service` 维护，写库后全量重建 Redis，网关轮询版本号热加载
- 场次与选座：票档、余票、座位按场次隔离。指定座与自动配座走同一个库存事务，Redis 异步刷新座位图。
- 库存：MySQL 原子更新票档、座位和库存流水。关闭、支付与退款通过持久任务确认座位或释放库存，库存流水支持反向对账。
- 实名限购与风控：下单准入按账号/证件每场额度原子预占（默认每账号 6 张、每证件 1 张，支持节目覆盖）；风控规则与黑名单命中时要求图形验证码或拒绝，决策审计落库，未知设备通过 `X-Device-Id` 参与风控。
- 出票与票夹：支付回调回写订单已支付后，订单分片记录出票任务，票务库异步出票（按订单号幂等）；另有定时补票兜底与出票超时自动整单退款；电子票支持签名二维码、票码与票面详情，出票、退款、改签都按业务号幂等。
- 按票退改：按票退票手续费（≥7 天 0%、48 小时至 7 天 10%、不足 48 小时 30%，开演前 2 小时截止）、同节目内任意场次/票档改签（只结算票价差、不收手续费、每票一次、开演前 2 小时截止）；补款创建独立 `CHANGE_DIFF` 支付单（默认原渠道、可切换，等待支付默认 10 分钟，超时撤销并恢复原票，迟到支付自动退款）；退差在换票成功后走独立可重试退款子流程；订单台账按业务号入账，票务任务幂等完成票状态与通知，库存释放与支付退款等远程步骤失败时由重试任务幂等补完，退款中与改签中互斥。
- 实名核销：`CHECKER` 核销员与管理员角色，按节目/场次授权；开演前 2 小时至开演后 30 分钟窗口，核验姓名与证件后 4 位，条件更新防重复核销，成功/失败均写入审计；管理员可在开演前且核销后 30 分钟内撤销核销（不恢复额度）。
- 用户角色与运营台：管理员可搜索用户并调整 `USER/CHECKER/ADMIN` 角色（角色变更撤销会话）；前端提供票夹、核销扫码台与票务管理页（限购/风控/黑名单/补票/核销员授权/用户角色）。
- 订单：下单幂等（clientToken + 请求状态机）、订单列表/详情、取消、支付状态轮询、10 分钟超时自动关单（Redis 延迟队列 + 数据库到期扫描兜底）。下单先本地完成实名限购/风控准入，再远程向 program 预占库存并本地落单；库存预占失败/超时由请求状态机补偿释放。
- 支付单按订单号幂等创建。支付侧支持同一订单多笔票级部分退款：票务按 `refundRequestNo` 发起，按订单累计处理中+成功金额不得超过实付，路由按退款请求号分片；改签补差创建独立 `CHANGE_DIFF` 支付单（业务类型/业务单号落库，`out_order_no` 保留原订单号末 4 位分片基因，回调/查单只确认支付、不触发原订单 PAID 通知）；支付服务按订单聚合可退余额（原订单支付 + 改签补款 - 改签退差/票退款），单笔退款跨多张支付单时拆分为父子退款单，父请求按子单汇总状态（全成功=成功、任一处理中=处理中、任一失败=失败并告警，已成功子单不重发）；旧的整单退款 `POST /api/pay/refunds` 仅 ADMIN 可用于无票历史订单，已出票订单必须走交易核心退票流程。退款申请先落库，渠道结果和订单同步独立重试；支付/退款成功后的订单回写通知落在 `d_pay_order_notification` 并由定时任务重试。**Mock 与支付宝沙箱双渠道**：Mock 渠道与 Mock 回调只在 `local`/`test` profile 注册；`AlipayPaymentChannel` 默认关闭，开启 `ticket.pay.alipay.enabled=true` 后支持电脑网站支付 `page.pay`、`trade.query`、`trade.refund`、`refund.query`（公钥模式 RSA2，自实现最小协议客户端，不引入官方 SDK），回调 `POST /api/pay/callback/alipay` 验签/核对应用与金额/幂等确认；支付查单补偿任务按 2 分钟~24 小时窗口、60 秒一批、指数退避扫描 NO_PAY 支付宝单，金额不一致/交易关闭会停止并告警。**渠道侧对账**：每日 02:20 对前一自然日，优先下载支付宝 `trade` 日账单（`alipay.data.dataservice.bill.downloadurl.query` + GBK zip/CSV 解析），账单不可用时降级逐笔 `trade.query`/`refund.query` 并标记 `BILL_FALLBACK`；差异写入对账批次/明细表，只报告不自动改状态，ADMIN 可手动指定窗口补跑并通过只读页 `/admin/pay-reconcile` 查看。密钥只走环境变量（`ALIPAY_APP_ID`/`ALIPAY_PRIVATE_KEY`/`ALIPAY_PUBLIC_KEY` 等），配置与沙箱冒烟步骤见 [支付宝接入](docs/alipay-integration.md)。
- 分库分表：订单 2 库 × 4 表、支付库 2 库 × 2 表（ShardingSphere-JDBC 5.5.3）；分片基因取自订单号末 4 位（`user_id % 10000`），按用户查与按订单号查路由到同一分片；交易核心的票务/限购/风控/核销表通过 `!SINGLE` 单表规则落在 `ticket_order_0`，与订单分片分别提交事务；`single-db` profile 可回退单库（`ticket_order`）对比排查
- 链路输出：订单支付后可短暂显示“已支付，出票中”；支付通知、退款、库存确认等远程步骤失败均有持久任务重试；出票/退款/核销按业务号幂等；订单-库存-支付三方对账继续覆盖远程边界（见「深度验证」）。

### 通知中心（RabbitMQ + Outbox + SSE）

- **业务事件**：支付出票 `TICKET_ISSUED`、按票退票 `TICKET_REFUNDED`、改签 `TICKET_CHANGED`、出票失败自动退款成功/最终失败 `TICKET_AUTO_REFUNDED`/`TICKET_AUTO_REFUND_FAILED`；事件载荷由交易核心在成功事务中生成展示快照，通知服务不回查交易库。
- **可靠投递**：交易核心在出票/退款/改签成功事务内写 `d_trade_notification_outbox`；逐条抢占，发布须 ACK 且未被退回，失败退避重试；通知服务按 `event_id` 幂等消费，手动 ack，失败有限重试后写 `d_notification_dead_letter`。
- **多渠道与韧性**：站内信始终必发；邮件/短信走 `NotificationChannel` SPI。邮件通过 `ticket.notification.channels.email.provider=mock|smtp` 切换：Mock 不连接外部服务；SMTP 使用 Spring Mail 发送 HTML + 纯文本兜底邮件，投递时通过用户服务内部联系方式接口解析真实邮箱并回写 `recipient` 快照；无邮箱为永久失败，查询失败/4xx/超时按临时失败重试并计入熔断，5xx 拒收直接 `FAILED` 不重试不计熔断。投递支持有界并发、发送超时与按渠道 Resilience4j 熔断，熔断打开保留 `PENDING` 且不消耗尝试次数；`d_notification_delivery` 按租约、退避重试。MailHealthIndicator 已关闭，避免 SMTP 故障拖垮服务健康状态。
- **用户偏好**：`GET/PUT /api/notification/preferences` 保存当前用户的邮件/短信开关，未保存时两项都开启；创建投递任务时按偏好跳过关闭的渠道，发送前再次复核并取消关闭渠道的 `PENDING` 任务，站内信不受影响。前端通知页提供对应设置。
- **故障治理与审计**：管理端 API 与静态页（`/api/notification/admin/index.html`，仅 ADMIN）提供死信分页/重放、最终失败投递分页/人工重试、管理操作审计和数据保留清理预览/手动执行；死信重放、失败投递重试、偏好变更记录操作人、结果及前后状态，冲突/拒绝记录原因。
- **实时未读**：SSE `GET /api/notification/notifications/stream` 推送未读数，事务提交后触发；Redis Pub/Sub 做跨实例广播并带实例标识去重，SSE 定时心跳；HTTP 列表/未读/已读接口仍是数据权威。
- **前端与指标**：Vue 3 顶栏铃铛角标、`/notifications` 通知列表与已读操作；Micrometer 记录发件箱发布、消费结果、投递结果与死信计数，另用 Gauge 暴露 Outbox 待中继数量/最老年龄、投递 PENDING/FAILED 数量与待处理死信数量（`/actuator/metrics`）。

### AI Agent（Spring AI 2.1）

- **贴心助手**：Function Calling 查询节目/票档、创建订单、查询最新订单
- **统一 AGENT**：默认智能入口，每轮 RAG + 只读票务工具（票夹/票详情/订单/改签选项/退票试算），证据由 RAG 与工具结果联合判定；`createOrder/changeTicket/refundTicket` 写工具由 `AI_AGENT_WRITE_ENABLED`（默认关闭）开启并经确认卡片执行，保留 assistant/rule/ops 兼容
- **规则助手**：RAG v2 —— 向量 + 关键词双路召回、RRF 融合、覆盖率重排；主检索走 ES 3 节点 BM25+kNN（dense_vector，`cjk` analyzer，多节点客户端轮询/故障摘除），ES 不可用时加载 Redis 快照做内存语义降级，Redis 也不可用时退回关键词；叠加 cross-encoder 精排（默认开启，模型缺失回退启发式）；Embedding 默认本机 Ollama `qwen3-embedding:0.6b`（1024 维），远程不可用时回退本地哈希；未发布知识版本时退回 classpath 知识库
- **检索增强**：ES BM25+kNN 混合检索（`title^2` + `content` 的 `cjk` 映射，异常回退内存 BM25+kNN；小语料/单实例可设 `RAG_RETRIEVAL_MODE=memory` 显式走内存+CE）；默认开启本地 ONNX `bge-reranker-base` cross-encoder 精排（模型放 `~/.ticket-models/bge-reranker-base`，缺失/加载失败只告警并回退启发式，不阻止启动）；`/api/agent/observability/rag` 与 `rag.reranker.active` gauge 暴露实际状态；含 100 题冻结集、40 题 hard no-answer 端到端与 146 题全量门槛校准；当前口径见 [AI 评测基线](docs/ai-eval.md)，模型下载与真实模型回归见 [RAG 精排](docs/rag-reranker.md)
- **知识库版本管理**：MySQL 不可变版本/文档/片段表；ADMIN 接口列出、从 classpath 或上传 Markdown 创建草稿、发布、回滚、重建索引；发布原子切换 active 版本并同步 ES/Redis，回滚复用已持久化向量/索引，多实例短轮询自动生效；前端 `/admin/knowledge` 管理页
- **拒答门槛与二次校验**：检索证据门槛不足直接拒答不调生成模型；有检索片段/工具结果的回答生成后经模型裁判二次校验（`supported/partial/unsupported`，普通裁判仅 `unsupported` 拒答，`partial` 保留提示；裁判超时/异常 fail-closed）；新增生成后确定性证据检查（写工具失败/结果未知却声称成功、显式引用片段/标题/来源不在本轮证据），`EVIDENCE_CHECK_MODE=off|shadow|enforce` 默认 `shadow`（只记录不改变回答）；高风险（工具调用）在 `enforce` 下要求独立裁判模型且仅 `supported` 放行；流式回答缓冲完整答案后校验再输出；指标 `ticket.ai.answer.guard`、`ticket.ai.chat{result=refused}` 与 `d_ai_trace` 记录
- **运维助手**：通过内置 MCP 工具服务（`/mcp` Streamable HTTP，随 agent 进程暴露）提供工具：服务列表、健康、JVM/GC/线程/CPU 指标、日志检索含按 traceId 查询；MCP 客户端不可用时降级为本地 OpsTools（服务列表、服务健康、JVM 内存、业务操作日志、AI 调用链路）；`/api/agent/observability/mcp` 可查连接状态
- **多模型切换**：`/api/agent/models` 列出可用模型，请求体 `model` 字段切换（DeepSeek / 千问等 OpenAI 兼容端点），不可用模型自动回退默认
- **模型容灾**：按模型独立熔断（连续失败 3 次/冷却 30 秒/半开探测）；请求模型优先、按配置顺序 fallback，仅首包前且仅对超时/连接/429/5xx 切换，4xx/内容策略不切换也不计熔断
- **跨轮下单幂等**：下单幂等键提升到会话级（Redis，userId+chatId+购票参数，TTL 30 分钟），跨轮追问/重试复用同一 token；只有 `newOrder=true` 才轮换；结果未知时保留 token 并自动查一次最新订单；Redis 故障普通下单退化为确定性哈希，`newOrder` fail-closed
- **写操作两步确认**：`createOrder` 标记 `requiresConfirmation` 后模型请求只暂停不执行；服务端预校验订单摘要并写一次性确认单（Redis，5 分钟、绑定用户/会话/工具/参数指纹），前端聊天流内卡片确认；确认接口返回 SSE 续跑，同步接口直接拒绝写工具
- **工具轮次预算与轨迹**：最多 5 轮工具调用（可配），超限后下一轮强制不带工具收尾；每轮模型/工具/耗时/token 写 `d_operation_log`（`AiRound`），不迁移 `d_ai_trace`
- **模型链路 PII 脱敏**：手机号/身份证/邮箱/银行卡在发给模型前替换为稳定占位符，回答流式/同步还原，工具参数还原、工具结果回传模型前再脱敏；偏好与会话摘要注入 system prompt 前同样经共享脱敏上下文；脱敏链路异常 fail-closed 拒绝本次模型调用
- **成本与预算**：主回答 + 工具多轮 + 裁判 token 合并落 `d_ai_trace`，按模型单价估算成本；默认每用户每日 20 万 token、每会话 5 万 token，80% 告警、100% 降级规则离线回答，支持按任务模型/fallback 路由与用户分钟级 AI 限流
- **规则缓存与记忆**：公共规则 RAG 答案缓存仅 RULE、首轮且未发生查询改写时命中，按知识库版本/模型/prompt 版本隔离；会话摘要（确定性截断）与用户显式偏好（查看/新增/删除、TTL、最多 20 条）优先从 KV 读取，偏好读写使用 Redis Lua CAS 避免并发丢更新；不做模型推断画像
- **反馈闭环**：`d_ai_feedback` 记录有用/没用、traceId、知识版本与工具轨迹，`/agent/feedback` 提供提交/列表/评测候选导出，前端助手消息底部提供反馈按钮；SSE `done` 携带 traceId，前端反馈提交携带 traceId（后端保留 chatId 回填兜底）
- 会话历史、调用链路（tokens/耗时/成功率）持久化与统计接口
- 未配置 AI Key 时服务可正常启动：规则助手仍走 RAG v2（embedding 不可用时回退本地哈希）返回命中原文与引用；贴心/运维助手返回「AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。」

### 治理与监控

- **配置中心**：Nacos（`ticket-framework/ticket-common-config` 自定义 ConfigData 客户端）；`ticket-common.yml` + `<服务名>.yml` 两级 dataId，启动拉取、运行期热更新（`@ConfigurationProperties` 自动重绑、`@RefreshScope` 刷新），Nacos 不可用时自动降级本地配置；默认配置在 `docker/nacos/config/` 版本化，`tools/nacos/seed-config.ps1` 一键发布
- **限流规则管理**：`ticket-admin-service` 维护规则（路径/维度/限额/窗口/优先级），写库后同步 Redis Hash 并递增版本号；网关轮询版本热加载，无动态规则时回退 yml 静态规则
- **监控中心**：`ticket-admin-service`（:10082，自研）从 Eureka 拉服务实例并聚合 `/actuator/health`、内存/CPU 指标，内嵌仪表盘自动刷新，异常实例可推送钉钉/企业微信 webhook
- **前端**：`frontend/`（Vue 3 + Vite）覆盖登录注册、节目/场次/选座下单（含风控图形验证码挑战）、订单与 Mock/支付宝支付、我的票夹（二维码/按票退票/改签补差退差与支付轮询）、通知铃铛与通知列表（SSE 实时未读、邮件/短信偏好）、核销扫码台、票务管理页（限购/风控/黑名单/补票/核销员授权/用户角色）、AI 统一 AGENT 默认入口（兼容三助手 SSE、含写操作确认卡片/反馈按钮/我的偏好）、知识库管理页、原管理端（节目/ES/限流规则/渠道）、监控中心入口、通知运维入口与支付渠道对账只读页

### 深度验证（可测量、可故障、可演进）

> 不满足于“能跑”：关键链路要能给出**指标、故障证据和评测基线**。

- **三方对账（库存-订单-支付）**：`d_reconcile_record` 落库 + `POST /api/order/admin/reconcile` 手动扫描 + 每 30 分钟定时任务；主对账 6 类 finding（缺扣减/缺释放/缺支付单/支付状态不一致/金额不一致/UNKNOWN）分级报告，跨服务查询失败降级为 UNKNOWN 不中断扫描；反向对账任务另有 `ORPHAN_DEDUCT`（见 `ReverseStockReconcileJob`）；指标 `ticket.order.reconcile.findings{type,severity}`
- **压测与故障注入**：`tools/loadtest/LoadTest.java`（零依赖，read-programs / order-create / mixed，p50/p95/p99 + 业务码分类）、`tools/jmeter/`（JMeter 5.6.3 读写计划，`HighConcurrencyContentionIT` 自动复用其 `order-create.jmx`）、`tools/loadtest/start-chain.ps1`（全量/降级两种启动形态）与 `tools/chaos/` 故障脚本（Redis 故障、重复支付回调）；`tools/chaos/assert-consistency.ps1` 可单独跑一致性断言（不依赖 Docker）。2026-12-20 补测热点库存争抢：64~256 买家抢 8~32 张共 12 轮，成功数精确等于库存、0 超卖/0 其他失败，全部请求 p95 中位 2.5~4.9s；JMeter 128/256 线程持续下单 0 错误，成功 QPS 64.48/83.39，p95 3.04/5.11s。历史实测数字、口径及限制以 [性能实测](docs/performance.md)、[故障演练](docs/chaos.md) 为准（按日期标注，不作为当前版本验收；Kafka 相关历史场景已随架构收敛移除）
- **通知可靠性**：Testcontainers RabbitMQ 集成覆盖出票/退款/自动退款通知、重复投递幂等、消费失败重试与死信落库、管理端重放、失败投递人工重试、发送前偏好取消、管理审计、保留清理、SSE 未读与新通知推送；`NotificationOutageIT` 暂停/恢复 broker，验证支付出票不回滚且 Outbox 恢复后补发。设计见 [ADR-0004](docs/adr/0004-notification-center.md)
- **监控深化**：指标历史环形缓冲（每实例 720 点）、`/api/admin/monitor/history`、`/api/admin/monitor/business`、`/api/admin/monitor/alerts`；告警状态机（DOWN 只发一次、恢复通知、持续异常不刷屏、实例消失不误报），仪表盘含内存/CPU 走势、告警表与业务指标折线
- **AI 深度**：当前口径（2026-12-20 最新一轮，103 个正式知识片段）：真实 Ollama `qwen3-embedding:0.6b`（1024 维）+ ES 9.4.9 `cjk` analyzer + cross-encoder 默认开启；小语料/单实例可用 `RAG_RETRIEVAL_MODE=memory` 显式走内存+CE（默认仍 ES+CE）；查询 embedding 带超时/熔断/查询向量缓存，只读工具结果在同一次模型调用内复用、写操作后失效。检索主对照（冻结 100 题）ES BM25+kNN+CE Recall@3=0.9033、FullRecall@3=0.8300、MRR=0.9617；无 ES 回退内存+CE 为 0.9133/0.8400/0.9767（ES+CE 低 1 题源于候选排序与 ES cosine 分数量纲，不是 cjk 未生效）；主 41 题四条链路 Recall@3=1.0000。门槛保持 `minEvidence=1 / minScore=0.25 / minCoverage=0.036 / minVector=0.47`（本轮未改阈值）：ES+cjk+CE 146/146 可答题通过、hard 40 门槛拦截 7/40；内存无 CE 15/40、内存+CE 16/40。hard 40 端到端（真实 DeepSeek chat+judge）：强化裁判提示词与拒答分类词后，内存+CE 与 ES+cjk+CE 均拒答 40/40，可答 41 题幻觉 0、误拒 0（单次真实模型运行，仍有非确定性）。统一 AGENT 同日两次真实模型回归为 40/40（工具 40/40、多轮 8/8）与 39/40（工具 39/40、多轮 7/8；第二次 agent-14 重复 getOrderDetail 超次数但答案通过），三角色基线 10/10（27227 tokens）。覆盖检索评测（`RagBaselineEvalTest`、`RagEmbeddingEvalTest`、`RagHoldoutConfidenceEvalTest`、`RagModesEvalTest`、`GuardCalibrationEsCjkTest`）、答案质量评测（`AnswerQualityEvalTest`、`AnswerQualityModelEvalTest`、`HardNoAnswerModelEvalTest`）、Agent 回归（`AgentBaselineModelEvalTest`）、reranker 回归（`OnnxCrossEncoderRerankerRealModelTest`、`CrossEncoderDefaultsTest`）、1500 条合成片段容量与 ES/Redis 降级测试、知识库版本管理测试；复现命令、口径与限制见 [AI 评测基线](docs/ai-eval.md)，reranker 见 [RAG 精排](docs/rag-reranker.md)；旧 41 题/44 题与旧 M3 Agent 报告仅作历史追溯（见 ai-eval.md 历史基线章节）。并补充多轮查询改写、引用来源、prompt 注入防护、全链路 PII 脱敏（含记忆注入）、工具审计、模型熔断与 fallback、跨轮下单幂等、写操作两步确认、工具轮次上限与每轮轨迹、偏好 CAS 并发（`PromptMemoryEnricherTest`、`UserPreferenceCasTest`、`SensitiveOutputFilterTest`、`PiiMaskingContextTest`、`OrderIdempotencyServiceTest`、`ToolRoundAdvisorTest`、`ModelErrorClassifierTest`、`ConfirmationStoreTest`）
- **业务指标**：`ticket.order.create{result}`、`ticket.stock.deduct{result}`、`ticket.stock.release{result}`、`ticket.ai.chat{result}`、`ticket.ai.tokens`、`ticket.ai.circuit{model}`、`ticket.ai.model.fallback{from,to,result}`；通知中心计数器含 `ticket.trade.notification.outbox.publish{event_type,outcome}`、`ticket.notification.consume{event_type,outcome}`、`ticket.notification.delivery{channel,outcome}`、`ticket.notification.dead_letter{reason}`，Gauge 含 `ticket.trade.notification.outbox.backlog`、`ticket.trade.notification.outbox.oldest_pending_age_seconds`、`ticket.notification.delivery.backlog{status}`、`ticket.notification.dead_letter.backlog{status}`

## 安全说明

- 密码、用户 JWT 密钥和数据加密密钥通过环境变量注入；通知中心使用的 RabbitMQ 账号密码走 `RABBITMQ_USER` / `RABBITMQ_PASSWORD`，不写进受跟踪文件。内部 REST 调用按服务签发 60 秒 JWT，私钥单独挂载；服务身份密钥列表见 `ServiceIdentityKeys`（gateway/trade/pay/agent 及集成测试；通知中心只需公钥）。
- 支付宝渠道密钥只走环境变量（`ALIPAY_APP_ID` / `ALIPAY_PRIVATE_KEY` / `ALIPAY_PUBLIC_KEY` / `ALIPAY_NOTIFY_URL` 等），默认关闭；AI 助手 PII 映射仅存当前请求内存或 5 分钟确认单 Redis，不落库；写操作确认单一次性消费且绑定用户、会话、工具与参数指纹。
- 网关、Feign 和持久补偿任务共享 W3C 追踪上下文，可将链路导出到 Jaeger。见 [服务身份与链路追踪](docs/deployment.md#43-服务身份与链路追踪)。
- `mvn -B -ntp -Pintegration verify` 使用 Docker 验证下单、支付、出票、按票退票、改签、额度并发、重复核销/补票、Redis Lua 以及通知中心的 RabbitMQ 重复投递/消费失败/死信重放/MQ 暂停恢复，并从 MySQL、Jaeger 和 `/actuator/metrics` 核对结果；前端测试与生产构建在 CI 的 `frontend` job。
- `docker/.env` 已被 `.gitignore` 忽略，**不要提交到 Git**；`docker/start-local.ps1` 不再内联任何密钥，缺失时直接报错退出
- 防复发：`tools/ci/check-secrets.ps1` 扫描全部已跟踪文件，命中已知泄露值 / `sk-` Key / 私钥块 / 配置项字面密钥即失败
- 2026-12-09：历史提交中曾出现明文密钥，已按 `.env` 轮换 `JWT_SECRET`、`INTERNAL_TOKEN`、`DATA_KEY`（未改写 git 历史）
- 生产环境请替换为密钥管理服务（Vault/KMS），并关闭 MySQL root 直连，使用最小权限账号

## 测试与质量检查

[测试指南](docs/testing.md)列出了核心类覆盖率门槛、隔离购票回归和 AI 独立评测入口。普通后端测试使用 JDK 21，浏览器购票回归需要 Docker、Node.js 和 Chromium。

## 目录

```
Ticket-System
├── frontend/           Vue 3 + Vite 前端（登录/节目/选座下单/订单/票夹/核销台/票务管理/AI/原管理端/监控）
├── tools/              压测器（loadtest）、故障注入/一致性断言（chaos）、Nacos 配置发布（nacos）
├── ticket-framework/   公共组件（core/config/web/mybatis/redis/security/sharding）
├── ticket-api/         服务间 Feign 契约与传输 DTO（user/program/order/pay/ticket/notification）
├── ticket-services/    9 个可独立部署的 Spring Boot 应用（Eureka、网关、用户、节目、交易核心、通知中心、支付、AI 助手、运维台）
├── sql/                MySQL 初始化脚本（01 用户+基础数据 / 02 节目 / 03 交易订单+票务 / 04 支付 / 05 Agent / 06 运维规则 / 07 授权 / 08 通知）
├── docker/             Dockerfile、compose、环境变量、构建脚本、Nacos 默认配置（nacos/config）
└── docs/               架构、规格、部署、性能、故障、评测
```

## 快速开始

前置：JDK 21、Maven 3.9+、Docker Desktop。Windows 本地脚本读取 `TICKET_JAVA_HOME` 或 `JAVA_HOME`。

已有 Docker 部署更新代码时，按[已有部署更新](docs/deployment.md#已有部署更新)重新打包并替换应用容器。该流程保留中间件容器和数据卷，并提供已有数据库的限流规则升级命令。下面的一键脚本用于首次启动。

```powershell
# 1. 准备环境变量（首次）
copy docker\.env.example docker\.env
notepad docker\.env    # 填写 MySQL/Redis/RabbitMQ 密码、JWT_SECRET、DATA_KEY、TICKET_ID_HMAC_KEY、TICKET_QR_SIGNING_KEY（AI Key 可选）

# 2. 一键打包 + 构建镜像 + 启动
.\docker\build-and-run.ps1
```

可选 [Redis 主从复制与哨兵](docs/redis-sentinel.md)。新环境将上面的启动命令改为 `.\docker\build-and-run.ps1 -RedisSentinel`。默认单机模式保持不变，两种模式使用独立数据卷，切换前请先阅读迁移说明。

不用 Docker 时（本机已有 MySQL 8.4 + Redis 7.4 + RabbitMQ 4，不需要 Docker Desktop）：

```powershell
copy docker\.env.example docker\.env    # 首次，填写 MySQL/Redis/RabbitMQ 密码和密钥
.\docker\start-local.ps1                # 先增量 mvn install，再启动 9 个后端进程并轮询健康状态
```

`docker\start-local.ps1` 会先做一次 `mvn -B -DskipTests install`：服务是按模块
`spring-boot:run` 单独启动的，框架/API 模块（`ticket-common-*`、`ticket-*-api`）没装进本地仓库时
会在依赖解析阶段就失败，所有端口都不会监听。确认依赖没改动、只想快速重启时可用
`.\docker\start-local.ps1 -SkipBuild` 跳过这一步。

数据库初始化、前端启动、常见问题等完整步骤见 [本地启动指南](docs/local-start.md)。

启动脚本会在 Nacos 就绪后自动把 `docker/nacos/config/` 下的默认配置发布到配置中心
（group=`ticket-system`），服务启动时会从 Nacos 拉取并支持热更新；Nacos 不可用时服务
自动降级为本地 `application.yml` 配置（import 均为 `optional:`）。

启动后：

| 地址 | 说明 |
|---|---|
| http://localhost:8080 | 统一网关（访问 `/` 会 302 到接口文档，网关本身不托管页面） |
| http://localhost:8080/swagger-ui.html | **统一接口文档**（全服务聚合，见 [docs/api-docs.md](docs/api-docs.md)） |
| http://localhost:5173 | 前端 UI（`cd frontend; npm run dev`，Vite 把 `/api` 代理到 8080） |
| http://localhost:8761 | Eureka 控制台 |
| http://localhost:8848/nacos | Nacos 配置中心控制台（演示环境未开鉴权） |
| http://localhost:8080/api/program/programs?page=1&size=10 | 节目列表（免登录） |
| http://localhost:8080/api/notification/admin/index.html | 通知运维台（死信、失败投递、审计与保留清理，仅管理员） |
| http://127.0.0.1:15672 | RabbitMQ management（账号同 `docker/.env` 的 `RABBITMQ_USER/PASSWORD`） |

## 架构文档

- [架构设计](docs/architecture/01-architecture-design.md)
- [服务实现规格](docs/architecture/02-service-spec.md)
- [座位图选座设计](docs/architecture/03-seat-selection.md)
- [Elasticsearch 搜索设计](docs/architecture/04-elasticsearch-search.md)
- [票务生命周期](docs/architecture/05-ticket-lifecycle.md)
- [部署与冒烟测试](docs/deployment.md)
- [统一接口文档](docs/api-docs.md)
- [支付宝沙箱接入与查单补偿](docs/alipay-integration.md)
- [版本矩阵决策（ADR-0001）](docs/adr/0001-version-matrix.md)
- [Nacos 配置中心决策（ADR-0002）](docs/adr/0002-nacos-config-center.md)
- [服务收敛与内部 Kafka 移除（ADR-0003）](docs/adr/0003-service-consolidation.md)
- [独立通知中心与 RabbitMQ 异步边界（ADR-0004）](docs/adr/0004-notification-center.md)
- [AI 助手工具调用安全与可靠性（ADR-0005）](docs/adr/0005-ai-agent-tool-safety.md)
- [支付渠道支付宝沙箱接入与查单补偿（ADR-0006）](docs/adr/0006-alipay-channel.md)
- [RAG 知识库与向量存储](docs/rag-vector-store.md)
- [知识库版本、ES 集群与回答校验（ADR-0007）](docs/adr/0007-rag-knowledge-index.md)
