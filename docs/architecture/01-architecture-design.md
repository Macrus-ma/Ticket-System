# Ticket-System 架构设计

> 本文是融合项目 `Ticket-System` 的架构基线。实现代码必须遵守本文的模块边界、分层规范与接口契约。
> 数据模型以 `sql/*.sql` 为准，交易链路的当前实现见第 6、7 节，部署方式见 `docs/deployment.md`。

## 1. 设计目标

将票务交易能力与 AI 助手能力整合为一个「票务后端 + AI Agent」项目：

| 能力来源 | 提供的能力 | 在 Ticket-System 中的位置 |
|---|---|---|
| 票务交易后端 | 用户、节目、票档、下单、支付、订单状态流转、缓存与库存并发控制 | `ticket-user/program/pay-service` + `ticket-gateway` + 交易核心 `ticket-trade-service` |
| 票务履约 | 实名限购与风控、出票/票夹、按票退票与改签（补差价/退差价）、实名核销与审计 | 交易核心 `ticket-trade-service` 的票务模块 + 前端票夹/核销台 |
| 用户通知 | 出票/退款/改签事件的站内信、邮件/短信通道、用户渠道偏好、死信/失败投递管理与 SSE 实时未读 | 独立 `ticket-notification-service` + RabbitMQ + 通知 Outbox |
| AI 助手 | 贴心助手（Function Calling）、规则助手（RAG）、运维助手（MCP 工具）、可观测 | `ticket-agent-service`（内置 MCP 工具服务） |

同时修复早期参考实现在分层、安全、幂等、一致性上的关键缺陷（见第 9 节）。

## 2. 技术栈

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 21 (LTS) | Maven `release=21`，容器运行镜像 `eclipse-temurin:21-jre` |
| Spring Boot | 4.2.0 | Spring Cloud 2026.0.0 的 BOM 声明基线，官方矩阵对齐 |
| Spring Cloud | 2026.0.0 | 用户指定；网关 / OpenFeign / LoadBalancer / Eureka |
| Spring AI | 2.1.0 | 用户指定；ChatClient、Tool Calling、RAG、MCP Server |
| MyBatis-Plus | 3.5.19（spring-boot4-starter） | 分页、乐观锁、逻辑删除 |
| MySQL | 8.4 | 每个部署单元独立 schema（database-per-service）；交易核心内订单分片表与票务单表共用 `ticket_order_0/1` |
| Redis | 7.4 | 读缓存、分布式锁、限流、登录会话、延迟队列；不参与库存写决策（库存权威在 MySQL） |
| RabbitMQ | 4（management） | 仅通知中心使用；Spring Boot 4.2 用 `spring-boot-starter-rabbitmq` 接入经典 RabbitMQ，交易核心通过通知 Outbox 发布 |
| ShardingSphere-JDBC | 5.5.3 | 订单 2 库 × 4 表、支付 2 库 × 2 表；票务单表通过 `!SINGLE` 并入交易核心数据源；分片基因取用户 ID/订单号末 4 位 |
| Elasticsearch | 9.4.9（服务端） | 节目中文检索；Java Client 由 Boot 4.2.0 BOM 管理（9.5.6） |
| Eureka | Spring Cloud Netflix 5.1.0 | 服务注册与发现（随 Cloud 2026.0.0 发布） |
| Nacos | 2.5.2（服务端） / nacos-client 2.3.2 | 配置中心：`ticket-common-config` 通过 Boot 4.2 ConfigData 扩展点接入，支持热更新 |
| springdoc-openapi | 3.2.1 | 在线接口文档 `/swagger-ui.html` |
| Lombok | 1.18.48 | 只用于 POJO |

> ✅ 版本矩阵：Boot 4.2.0 + Cloud 2026.0.0 + AI 2.1.0 为官方对齐组合。
> Cloud 2026.0.0 的 BOM 声明 `spring-boot.version=4.2.0`，其 `SpringBootVersionVerifier` 默认接受 Boot 4.2，
> 因此兼容性校验保持开启，不再通过 `spring.cloud.compatibility-verifier.enabled=false` 绕过。
> 版本漂移由 `tools/ci/verify-matrix.ps1` 检查，决策背景见 `docs/adr/0001-version-matrix.md`。

## 3. 总体架构

```mermaid
flowchart LR
    FE[前端 / 调用方] --> GW[ticket-gateway :8080]
    GW --> US[ticket-user-service :8091<br/>用户/购票人/地区/渠道]
    GW --> PS[ticket-program-service :8083<br/>节目/场次/票档/库存/搜索]
    GW --> TR[ticket-trade-service :8084<br/>准入/订单/出票/退改/核销]
GW --> NT[ticket-notification-service :8089<br/>站内信/邮件短信/SSE/死信、投递与审计运维]
    GW --> PAY[ticket-pay-service :8085]
    GW --> AG[ticket-agent-service :8086<br/>AI 助手 + 内置 MCP]
    GW --> ADMIN[ticket-admin-service :10082<br/>监控中心 + 限流规则]
    AG -->|Function Calling / Feign| US
    AG -->|Function Calling / Feign| PS
    AG -->|Function Calling / Feign| TR
    TR -->|购票人/验证码| US
    TR -->|库存预占/释放/确认| PS
    TR -->|创建支付单/部分退款| PAY
    PAY -->|订单查询/支付与退款回写| TR
    TR -->|通知事件 Outbox| MQ[(RabbitMQ 4)]
    MQ -->|ticket.notification| NT
    US & PS & TR & PAY & AG & NT --> MYSQL[(MySQL 8.4)]
    US & PS & TR & PAY & AG & ADMIN & NT --> REDIS[(Redis 7.4)]
    PS --> ES[(Elasticsearch 9.4.9)]
    GW & US & PS & TR & PAY & AG & ADMIN & NT --> EUR[Eureka 服务发现]
    GW & US & PS & TR & PAY & AG & ADMIN & NT --> NACOS[Nacos 配置中心]
```

设计原则：

1. **database-per-service**：部署单元只能访问自己的库，跨服务数据通过 API 获取，禁止跨库 JOIN。
   交易核心使用一个逻辑数据源。订单分片和票务单表可能位于不同物理库，分别提交本地事务。
2. **同步预占库存、本地事务落单**。准入与额度先提交，订单和请求同分片提交，支付后异步出票。
   原 Kafka `order-create` / `order-paid` 与旧发件箱已移除，参见 [ADR-0005](../adr/0005-trade-consistency.md)。
   对 program 的库存预占/释放/确认与对 pay 的支付/退款仍是远程步骤，通过请求状态机、持久任务、重试与对账表保证最终一致。
   用户通知是独立的外部副作用边界：交易成功事务只写通知 Outbox，通知中心通过 RabbitMQ 异步消费（ADR-0004），
   不让渠道延迟、消费重试或 SSE 连接进入交易事务；这不是恢复原 Kafka 内部桥接。
3. **网关统一入口**：鉴权、traceId、限流、CORS 只在网关做一次；下游不信任外部 Header，只接受网关签发的短期 `X-Ticket-Gateway-Token` 并验签恢复用户。
4. **服务分层**：Controller 通过 Service 接口调用业务实现，数据访问集中在 Mapper 和 Repository。
   交易核心内 order/ticket 按原包结构并存，跨模块调用显式收口到应用服务接口。
5. **配置中心非强依赖**：可调参数放 Nacos 并支持热更新，但所有 `spring.config.import` 都写
   `optional:`，Nacos 不可用时用本地 `application.yml` 正常启动；密钥类配置仍走环境变量。

## 4. 模块划分

```
Ticket-System
├── ticket-framework/                 # 可复用基础组件（自动被业务服务扫描 com.ticket.common）
│   ├── ticket-common-core            # Result/错误码/异常/雪花 ID/用户上下文/常量
│   ├── ticket-common-config          # Nacos 配置中心客户端（ConfigData + 热更新，见 ADR-0002）
│   ├── ticket-common-web             # 全局异常、traceId、网关令牌验签、Feign 服务令牌
│   ├── ticket-common-mybatis         # MyBatis-Plus 插件、BasePO、审计字段自动填充
│   ├── ticket-common-redis           # 分布式锁（含定时任务续期）、Lua 执行器、固定窗口限流
│   ├── ticket-common-sharding        # 属性 → ShardingSphere YAML → DataSource、复合分片算法
│   └── ticket-common-security        # JWT 签发/校验、登录会话键、服务身份签名
├── ticket-api/                       # 服务间契约：Feign 客户端 + 传输 DTO/枚举
│   ├── ticket-user-api
│   ├── ticket-program-api
│   ├── ticket-order-api
│   ├── ticket-pay-api
│   ├── ticket-ticket-api
│   └── ticket-notification-api      # 通知事件契约：事件信封、三种交易结果 payload、队列常量
├── ticket-services/                  # 9 个可独立部署的 Spring Boot 应用
│   ├── ticket-gateway                # 8080 网关（WebFlux）
│   ├── ticket-user-service           # 8091 用户/登录/购票人/地区/渠道（合并原 base-data）
│   ├── ticket-program-service        # 8083 节目/分组/场次/票档/库存
│   ├── ticket-trade-service          # 8084 交易核心：下单准入/限购风控/订单/出票/退改签/核销（原 order+ticket）
│   ├── ticket-notification-service   # 8089 通知中心：事件消费/站内信/邮件短信通道/偏好/死信与失败投递管理/审计/保留清理/SSE
│   ├── ticket-pay-service            # 8085 支付/退款
│   ├── ticket-agent-service          # 8086 AI 助手（Spring AI）+ 内置 MCP 工具服务（/mcp）
│   ├── ticket-admin-service          # 10082 监控中心（Eureka + actuator 聚合，自研）+ 限流规则管理（原 customize）
│   └── ticket-eureka-server          # 8761 服务注册与发现
├── frontend/                         # Vue 3 + Vite 前端
├── sql/                              # 初始化脚本
├── docker/                           # Dockerfile 与 docker-compose.yml
└── docs/                             # 架构、部署、性能、故障演练、评测
```

## 5. 分层规范（每个业务服务内部）

以交易服务为例，技术层在前，订单、票务和通知在层内区分。

```text
com.ticket.trade
├── TradeServiceApplication.java
├── controller/{order,ticket,notification}
├── service/{order,ticket,notification}
├── service/impl/{order,ticket,notification}
├── entity/{order,ticket,notification}
├── mapper/{order,ticket,notification}
├── repository/{order,ticket,notification}
├── repository/impl/{order,ticket,notification}
├── rule/{order,ticket}
├── dto/
├── converter/
├── job/
└── typehandler/
```

- Controller 接收请求、校验输入、调用业务接口并组装响应。内部接口、任务和消息消费者也要遵守对应的权限与幂等规则。
- 业务入口按职责拆分。下单从 OrderCreationServiceImpl 进入，发起支付和支付回调由 OrderPaymentServiceImpl 处理。用户取消和超时取消分别走 OrderCancellationServiceImpl、OrderTimeoutApplicationServiceImpl。
- 订单实体保存字段。OrderStateMachine 检查合法状态变化，OrderAmounts 计算净实付。状态变化能否落库由 Mapper 的条件更新决定。
- ServiceImpl 和独立事务组件管理事务。支付回写与库存确认任务、出票任务同事务，实际出票独立提交。超时关单额外检查过期时间。避免把跨服务调用移入数据库事务。
- 退款流水、地区、节目分类等单表操作直接使用 Mapper。订单主表、明细、购票人由 OrderRepositoryImpl 统一保存和批量装配。
- 简单表可直接映射 Entity。涉及证件明密文、复杂格式、历史兼容、独立只读对象时保留 PO 和转换器。对外 DTO、VO 与实体分开。
- 跨服务调用只能通过 `ticket-api` 中的 Feign 客户端，禁止手写 RestTemplate 拼 URL。
- 每个服务统一使用 `Result<T>` 返回；业务失败抛 `BusinessException`，禁止返回 null 当错误。

## 6. 核心链路

### 6.1 登录与鉴权

```mermaid
sequenceDiagram
    participant C as 客户端
    participant G as 网关
    participant U as 用户服务
    participant R as Redis
    C->>G: POST /api/user/auth/login 或 /browser-login
    G->>U: 转发（白名单）
    U->>U: BCrypt 校验 + 登录失败计数（5 次锁 15 分钟）
    U->>R: 写会话 generation + session key（TTL 与 JWT 一致）
    U-->>C: Result{token}（浏览器另下发 HttpOnly Cookie ticket_session）
    C->>G: 业务请求 Bearer/token 头或 Cookie
    G->>G: 校验 JWT + Redis 会话一致性（Lua 比较 generation/session）
    G->>G: 剥离外部身份头，签发 X-Ticket-Gateway-Token（RS256，15 秒）
    G->>U: 转发
    U->>U: TicketRequestContextFilter 验签，写入 UserContext
```

- 网关在转发前移除 `Authorization`、`Cookie`、`token` 以及外部伪造的 `X-User-Id` / `X-User-Role`，只签发给下游 `X-Ticket-Gateway-Token`（绑定目标服务、方法、路径和用户，15 秒有效）；下游验签失败直接 403。
- 会话校验失败返回 401；Redis 会话校验不可用返回 503，不静默放行登录态。浏览器登录走 `browser-login` 下发 `HttpOnly` Cookie；脚本也可用 `Authorization: Bearer` 或 `token` 头。
- 内部接口 `/internal/**`、`/channel/internal/**` 需要 Feign 自动附加的 `X-Service-Token`（RS256，60 秒，校验签发方、目标服务 audience 与有效期），网关不路由这些路径。

### 6.2 下单（d_order_request → 本地准入 → 库存预占 → 本地落单）

```mermaid
sequenceDiagram
    participant C as 客户端
    participant O as 交易核心（请求线程）
    participant DB as MySQL（订单分片）
    participant P as 节目服务
    participant R as Redis
    participant T as 票务模块（同进程本地事务）
    C->>O: POST /api/order/orders {... clientToken}
    O->>DB: 检查历史订单，按用户和 token 唯一键插入 ADMITTING
    O->>T: 读取实名快照并评估风控，挑战时记录 CHALLENGED 等待客户端重试
    T->>DB: 票务库预占实名额度
    T-->>O: 返回已核验购票人快照，原请求继续持有租约
    O->>P: Feign 预占库存（普通或批量扣减，MySQL 事务）
    P-->>O: 服务端定价 + 座位快照
    O->>DB: 订单分片事务核对租约并提交 CREATED、订单、明细和购票人快照
    O->>R: 写关单延迟队列（10 分钟）
    O-->>C: 返回持久化订单（落库失败/并发时返回 pending 供轮询）
```

- 首次请求按 `ADMITTING → CREATED` 推进。任务恢复已通过准入的请求时进入 `REQUESTED`。验证码挑战进入 `CHALLENGED`，需原用户使用原 token 提交验证码。请求 5 分钟截止。准入成功后复用实名快照，崩溃恢复时重新核对购票人和占位。预占库存失败需要补偿时进入 `COMPENSATING → FAILED`。
- **幂等**：`d_order_request` 唯一键 `(user_id, client_token)` 是唯一入口；同 token 不同参数按 SHA-256 `fingerprint` 返回 40900；FAILED 是粘性终态，重试返回原失败结果，重新下单需换新 token；`d_order` 的 `(user_id, client_token)` 唯一键仅兼容历史数据。
- **下单链路不再使用 Kafka/旧发件箱**：订单落库在同一请求线程本地事务完成；查不到（并发尚未提交/失败补偿中）返回 `pending=true`，客户端轮询订单状态，`failureCode` 表示失败原因。通知中心另有一条只服务用户通知的 Outbox（见 6.7），不参与下单事务。
- **请求重试与补偿**：远程库存预占失败/超时按可重试与不可重试处理；不可重试、请求过期或并发补偿进入 `COMPENSATING`，`OrderCreationService.retryRequests` 调用本地票务释放额度并远程释放库存后置 `FAILED`；取消、支付确认、退款产生的库存确认/释放由 `d_order_stock_task` + `OrderStockTaskJob` 持久化重试。
- **防超卖**：库存扣减只在节目服务的 MySQL 事务内完成（订单预占行锁 + 票档条件更新 + `d_seat` 锁定 + `d_stock_log` 幂等），交易核心不直接改库存表。
- **超时关单**：落库成功后写 Redis ZSet；`OrderTimeoutApplicationService` 每 10 秒合并「DB 到期扫描 + ZSet」，用 `status=待支付 AND expire_at<=now` 的 CAS 关单，并在同一事务写 RELEASE 库存任务；Redis 不可用时仍扫描数据库。
- **对账**：`d_stock_log` 记录每次扣减/释放；`ReconcileClassifier` + `ReconcileServiceImpl` 做订单-库存-支付三方对账并落 `d_reconcile_record`（只报告，不自动改数据）；`ReverseStockReconcileJob` 反查孤立扣减，对已进入 FAILED 的请求补释放库存，其余异常落对账记录。

### 6.3 支付、出票与退款

1. 交易核心 `POST /api/order/orders/{orderNumber}/pay` → Feign 创建支付单；支付单号 `P + 订单号` 唯一，按 `orderNumber` 幂等，重复请求复用同一笔。
2. 支付渠道支持 `MOCK`（`local`/`test` 配置下注册，默认演示）与 `ALIPAY`（`ticket.pay.alipay.enabled=true` 显式开启）。支付宝渠道使用公钥模式 RSA2 与自实现最小协议客户端，支持 `page.pay`、`trade.query`、`trade.refund`、`refund.query`；支付宝异步回调入口 `POST /api/pay/callback/alipay` 依次验签、核对 `app_id`/订单/金额，再按 CAS 幂等确认支付并写通知。支付查单补偿任务 `AlipayQueryCompensationJob` 按 2 分钟~24 小时窗口、60 秒一批、指数退避扫描 `NO_PAY` 支付宝单，金额不一致或交易关闭时停止查询并记录日志。Mock 回调入口仍为 `POST /api/pay/callback/mock`。密钥只走环境变量，配置与冒烟步骤见 [支付宝接入](../alipay-integration.md)。
3. 回调按 `outOrderNo` 查支付单并校验金额；`RefundPersistenceService.confirmPayment` 把支付单 CAS 1→3，并在同一事务写 `d_pay_order_notification` 的 PAID 通知；`PayOrderNotificationService` 至少一次重试投递，调用交易核心 `markPaid`（订单 CAS 1→3，校验订单号/金额/过期时间）。交易核心在订单分片同时提交支付状态、库存确认和出票任务。出票失败后由票务任务重试。订单已取消或支付超时返回 40902 时，支付服务先落整单退款再确认通知。
4. 退款：票级部分退款由交易核心按 `refundRequestNo` 发起，支付侧按请求号幂等、按订单累计处理中+成功金额不超过实付；旧整单退款 `R + 订单号` 一单一次、仅 ADMIN 用于无票历史订单（已出票订单会因 `hasTickets` 校验被拒绝）。申请先落 `d_refund_bill`（处理中），`RefundServiceImpl` 定时重试：先按退款号查渠道，未找到才发起退款；成功后 `confirmChannel` 置退款成功、支付单 3→4、写通知；整单退款通知交易核心 `markRefunded`（订单 3→4）后确认同步。票级退款成功后，交易核心在本地把票标记已退款、写订单退款台账并释放额度，库存释放通过 program 远程接口并带重试。渠道明确拒绝时标记失败（终态，不再自动重试）；查询异常/待确认保留处理中继续重试。先查后退避免重复退款。
5. 所有状态更新使用 `UPDATE ... WHERE status = #{expected}` 的 CAS；支付/退款通知都落 `d_pay_order_notification` 由重试任务投递。

### 6.4 选座下单

```mermaid
sequenceDiagram
    participant C as 客户端
    participant O as 交易核心
    participant P as 节目服务（MySQL）
    participant R as Redis
    C->>O: POST /api/order/orders {seatMode:SPECIFIC, seatNos:[...]}
    O->>O: 下单幂等校验、登记请求、核对购票人
    O->>R: 按订单号短时预占指定座位
    break 座位已被其他订单预占
        O-->>C: 返回抢座冲突
    end
    O->>O: 风控和实名限购准入
    O->>P: Feign 扣减库存
    P->>P: 事务：订单预占行锁 → 票档 CAS → d_seat 条件锁定 → d_stock_log → 缓存任务
    P->>R: 缓存任务发布票档座位视图（ticket:seat:view:*，30 秒）
    P-->>O: 座位快照 + 余票
    O->>R: 仅清理该订单的临时预占
    O->>O: 订单落库（tickets 带真实座位）
    Note over P: 支付成功 → confirmSeats：锁定→已售<br/>取消/超时/退款 → release：回退未售 + 余票
```

- 座位图：`GET /api/program/programs/{id}/seat-map?categoryId=&showTimeId=`，布局懒生成到 `d_seat`。
- 详细设计（状态、事务、幂等）见 `03-seat-selection.md`；Redis 负责座位视图缓存及指定座位的短时预占，库存以 MySQL 为准。

### 6.5 节目搜索（Elasticsearch）

- 节目列表与 AI 内部搜索优先走 ES：`multi_match(title^4, subtitle^2, venueName^2, cityName, description)`
  + `categoryId/areaId/status` 过滤 + `showTime/minPrice/maxPrice` 排序，cjk 分词支持中文。
- 索引同步：启动时自动建索引并全量重建；管理端新增/编辑/上下架实时更新；`POST /api/program/admin/es/reindex` 手动重建。
- 降级：ES 未启用或查询异常时自动回退 MySQL `LIKE`，接口结构不变；ES 故障不影响服务启动。
- 详细设计见 `04-elasticsearch-search.md`。

### 6.6 AI Agent

```mermaid
flowchart LR
    U[用户] -->|POST /api/agent/chat 流式| AG
    AG --> A{助手类型}
    A -->|assistant| T1[Function Calling: 节目/票档/下单/最近订单]
    A -->|rule| RAG[RAG v2: 本地哈希 Embedding + 关键词混合召回 + RRF + 重排 + 引用]
    A -->|ops| T2[MCP 工具 + 本地 OpsTools 兜底]
    A --> G[Guardrail: 注入拦截 + 日志脱敏]
    AG --> HIST[(d_chat_history)]
    AG --> TRACE[(d_ai_trace)]
```

- 模型来源是 `ticket.ai.models[]`（OpenAI 兼容端点，`ticket.ai.default-model` 兜底）；`AiModelRegistry` 首次使用时构建并缓存 `ChatClient`，请求的 `model` 不可用时按「默认模型 → 首个可用模型」回退。`spring.ai.openai.*` 仅保留兼容配置，不是聊天模型来源。
- 无可用 Key 时：规则助手仍返回离线检索原文与引用；其他助手同步接口抛 `AI_MODEL_NOT_CONFIGURED`（文案「AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。」），流式推送该提示后以 `done` 结束。
- RAG：默认本地哈希 Embedding（512 维，可配置）+ 关键词混合检索、RRF 融合与重排；仅在 `rag.version<2`、向量索引不可用或向量检索异常时降级为纯关键词。系统提示由 `AssistantPrompts` 每次请求注入，规则助手只能依据提供的官方规则片段，未覆盖必须说明规则库未收录，禁止编造。
- 对话支持多轮历史；规则回答带引用来源，同步接口返回 `sources`。编排层具备：输入防护（prompt 注入拦截 + 日志 PII 脱敏）、模型链路 PII 全链路脱敏（手机号/身份证/邮箱/银行卡，输入脱敏、输出与流式还原、工具参数还原、工具结果回传模型前脱敏，失败 fail-closed）、每模型独立熔断（连续失败 3 次/冷却 30 秒）与按配置顺序 fallback（仅首包前、仅超时/连接/429/5xx 等可重试错误切换，4xx/内容策略不切换且不计熔断）、跨轮下单幂等（Redis 会话级 token，30 分钟 TTL，`newOrder` 显式轮换，Redis 故障确定性哈希兜底，结果未知保留 token 并自动查一次最新订单）、写操作两步确认（`createOrder` 标 `requiresConfirmation` 暂停、5 分钟一次性确认单、预校验订单摘要、前端确认后 SSE 续跑、同步接口拒绝写工具）、工具轮次上限 5 轮（超限下一轮强制不带工具）与 `d_operation_log` 每轮轨迹（`AiRound`）。`d_ai_trace.model` 记录实际模型，离线/防护/熔断时记录 `rag-hybrid`/`rag-keyword`/`guardrail`/`circuit-open` 等标记。
- 运维助手通过 MCP 客户端调用 agent 内置 MCP 工具服务的 `/mcp`（GC/线程/CPU/按 trace 查日志等，端口 8086），MCP 不可用时降级到本地 `OpsTools`（服务列表/健康/JVM/操作日志/AI 链路）；两者部分重叠、能力互补。
- 会话历史自研表 `d_chat_history`（不依赖 Spring AI 的 Session/ChatMemory，避免 2.1 迁移期的表结构问题），每轮取最近 N 条消息拼入 Prompt。
- 可观测：每次调用记录模型、tokens、耗时、成功/失败到 `d_ai_trace`，提供统计接口。

### 6.7 通知中心

通知中心是交易结果到用户渠道的异步出口，不改变交易主事务边界：

1. 交易核心在出票（`TicketIssuanceService.issue`）、按票退款最终落库（`TicketRefundPersistenceService.complete`）、
   改签最终落库（`TicketChangePersistenceService.complete`）的本地事务内，向 `d_trade_notification_outbox`
   追加一条通知事件；出票失败整单自动退款成功/最终失败也分别在退款状态事务内追加订单级事件；
   事件 ID 由订单号/退款单号/改签单号确定性生成。
2. `NotificationOutboxRelayJob` 定时扫描 `ds_0.d_trade_notification_outbox`，以 `claim_token` 租约抢占、
   发布到 RabbitMQ 并等待 publisher confirm；确认成功才置 `SENT`，broker 故障时按指数退避重试，
   不阻塞支付/出票/退款/改签响应。
3. RabbitMQ 拓扑：交换机 `ticket.notification.exchange`、队列 `ticket.notification.queue`、
   死信交换机/队列 `ticket.notification.dlx` / `ticket.notification.dlq`；交易与通知服务都声明同一拓扑。
4. 通知服务监听主队列，手动 ack；按 `event_id` 幂等写入 `d_notification`，同时按通道路由和用户偏好写
  `d_notification_delivery`（站内信始终必发，邮件/短信走 `NotificationChannel` SPI，邮件支持 Mock/SMTP 开关、短信当前 Mock；
   `d_notification_preference` 按用户控制之后的邮件/短信任务是否创建，并在发送前再次复核）。
5. 消费异常有限重试后落 `d_notification_dead_letter`；只有死信落库失败才拒绝进 RabbitMQ DLQ。
   死信可由管理员在 `/api/notification/admin/index.html` 查看并重放，重放原始消息回主队列。
6. 站外投递由 dispatcher 以有界并发工作池、租约、退避和最大次数驱动；渠道调用受 Resilience4j
   超时与按渠道熔断保护，熔断打开时保留 `PENDING` 且不消耗尝试次数；失败达到上限置 `FAILED`，不阻塞站内信。
   管理员可查看失败投递并触发人工重试：只把 `FAILED` 条件更新为 `PENDING` 并清零尝试次数，再由 dispatcher 异步发送。
7. 用户可单独关闭邮件或短信，站内信不受影响；发送前复核发现渠道已关闭时，已抢占的 PENDING 任务取消为
   `CANCELLED` 且不调用渠道，已 SENT/FAILED 的记录不回溯修改。
8. 未读数变化通过事务提交后的 `NotificationUnreadBroadcaster` 更新本实例 SSE，并经 Redis Pub/Sub
   频道 `ticket:notification:unread` 广播到其他实例；实例 ID 去重，SSE 定期发送注释心跳。
9. 死信重放、失败投递重试与偏好变更写入 `d_notification_audit`，成功记录操作人和前后状态，
   冲突/拒绝/失败记录结果与原因；死信重放、失败投递重试、偏好变更可在通知运维台查询。
10. Micrometer Gauge 暴露 Outbox 待中继数量/最老事件年龄、投递 PENDING/FAILED 数量、待处理死信数量；
    定时任务按保留期清理已结束历史数据，并支持管理员在运维台预览和手动执行。

完整决策、边界与测试见 [ADR-0004](../adr/0004-notification-center.md)。

## 7. 数据设计

每个服务独立数据库，统一使用雪花 ID（应用层生成），审计字段 `create_time/update_time/deleted`。

| 数据库 | 表 | 说明 |
|---|---|---|
| `ticket_user` | `d_user` | 用户（mobile/email 唯一，BCrypt 密码） |
| | `d_ticket_user` | 购票人（按 user_id 索引） |
| | `d_area` | 地区树（parent_id + type，原 base-data 并入） |
| | `d_channel` | 渠道配置（code 唯一；密钥加密/环境变量注入，原 base-data 并入） |
| `ticket_program` | `d_program` | 节目（状态、开演时间、城市/场馆） |
| | `d_ticket_category` | 票档（价格、总库存、DB 余量、version 乐观锁） |
| | `d_seat` | 座位（show_time_id+seat_no 唯一，sell_status 0未售/1锁定/2已售，order_number 归属） |
| | `d_stock_log` | 库存扣减/释放流水（order_number+type 唯一，记录 seat_mode/seat_info） |
| | `d_stock_reservation` | 订单级库存预占行（order_number 主键，released 标记；扣减/释放/确认共用行锁与幂等） |
| | `d_stock_cache_task` | 库存变更驱动的座位视图缓存任务（category_id+show_time_id，revision 单调递增） |
| `ticket_order_0/1`（交易核心） | `d_order` | 订单（order_number 唯一、user_id+client_token 唯一、状态、version；**分片，见 7.1**） |
| | `d_order_item` | 票档明细快照（分片） |
| | `d_order_ticket_user` | 购票人快照（分片） |
| | `d_order_request` | 下单幂等请求（user_id+client_token 唯一、fingerprint、ADMITTING/CHALLENGED/REQUESTED/CREATED/COMPENSATING/FAILED、租约与截止时间；分片） |
| | `d_order_refund_ledger` | 票级退款台账（ticket_refund_no 唯一；分片） |
| | `d_order_stock_task` | 持久化库存任务（order_number+operation 主键，CONFIRM/RELEASE；分片） |
| | `d_reconcile_record` | 三方对账结果（order_number+type+checked_at 唯一；分片） |
| | `d_ticket` 等 12 张票务单表 | `d_ticket`、`d_ticket_quota_holder`、`d_ticket_quota_account`、`d_ticket_quota_identity`、`d_ticket_purchase_rule`、`d_risk_rule`、`d_risk_blacklist`、`d_risk_decision`、`d_ticket_verify_log`、`d_ticket_verifier_assignment`、`d_ticket_refund`、`d_ticket_change`；通过 `!SINGLE` 规则仅在 `ticket_order_0` 创建，供本地事务访问 |
| | `d_trade_notification_outbox` | 通知事件发件箱（`ds_0` 单表，`event_id` 唯一；与出票/退款/改签本地事务同写） |
| `ticket_pay` | `d_pay_bill` | 支付单（out_order_no 唯一、渠道、状态；**分片，见 7.1**） |
| | `d_refund_bill` | 退款单（out_order_no 唯一、一单一次；分片） |
| | `d_pay_order_notification` | 支付/退款回写订单的持久通知（order_number+operation 主键；分片） |
| | `d_mock_refund` | MOCK 渠道退款回执（order_number 唯一；分片） |
| `ticket_agent` | `d_chat_session` | 会话（chat_id 唯一） |
| | `d_chat_history` | 消息（chat_id + 时间索引） |
| | `d_ai_trace` | AI 调用链路（trace_id、tokens、耗时） |
| | `d_operation_log` | 业务操作日志（供运维助手查询，service/level/trace_id 索引） |
| `ticket_admin` | `d_rate_limit_rule` | 网关限流规则（原 customize 库并入；写库后重建 Redis） |
| `ticket_notification` | `d_notification` / `d_notification_delivery` / `d_notification_dead_letter` / `d_notification_preference` / `d_notification_audit` | 站内信（`event_id` 唯一、用户+时间/已读索引）、站外投递任务（`event_id`+`channel` 唯一、租约/退避）、消费死信与重放状态、用户邮件/短信开关（`user_id` 唯一）、管理操作审计（操作人/动作/结果/前后状态） |

索引原则：唯一业务键建唯一索引；列表查询按 `(user_id, create_time)`、`(status, create_time)` 建组合索引；
禁止在 SQL 中使用 `SELECT *` 与无分页的全表查询。

### 7.1 订单与支付的分库分表（ShardingSphere-JDBC 5.5.3）

**为什么只分订单与支付**：订单主表是唯一随交易量线性增长、且写多读多的表，支付单/退款单与订单 1:1。
用户表的访问是「按手机号/邮箱登录 + 按 id 查资料」两个点查，分片后每次请求会被放大成 2~4 次跨库查询，
而且 mobile/email 唯一键无法跨分片保证唯一（注册并发会写出重复账号）；节目表以 ES/缓存读为主、数据量小，分片收益为负。
所以用户库与节目库保持单库，订单库、支付库做分库分表。

| 逻辑表 | 物理拓扑 | 分片键 | 路由算法 |
|---|---|---|---|
| `d_order` | 2 库 × 4 表（`ticket_order_0/1` × `d_order_0..3`） | `user_id`、`order_number` | 基因 = 末 4 位；表 = 基因 % 4，库 = (基因 / 4) % 2 |
| `d_order_item` | 2 库 × 4 表 | `order_number` | 同上（基因相同 ⇒ 与主表物理同位） |
| `d_order_ticket_user` | 2 库 × 4 表 | `order_number` | 同上 |
| `d_order_request` | 2 库 × 4 表 | `user_id`、`order_number` | 同上（请求行与订单同分片） |
| `d_order_refund_ledger` / `d_order_stock_task` / `d_reconcile_record` | 2 库 × 4 表 | `order_number` | 同上（台账/任务/对账行与订单物理同位） |
| `d_ticket` 等 12 张票务单表 | `ticket_order_0` 单表（`!SINGLE`） | 无 | 固定路由 `ds_0`，独立于订单分片事务 |
| `d_pay_bill` | 2 库 × 2 表（`ticket_pay_0/1` × `d_pay_bill_0..1`） | `order_number`、`out_order_no` | 表 = 基因 % 2，库 = (基因 / 2) % 2 |
| `d_refund_bill` | 2 库 × 2 表 | `order_number`、`out_order_no` | 同上 |
| `d_pay_order_notification` / `d_mock_refund` | 2 库 × 2 表 | `order_number` | 同上 |

注册用户时通过 `SnowflakeIdGenerator.nextUserId()` 轮转低三位。普通发号和用户发号共用时间戳、序列与同步锁。用户序号跨毫秒按 0～7 轮转，在同毫秒内从下一可用值向前对齐，超过 4095 则等待下一毫秒。普通发号仍逐个递增。这样可避免低频注册时序列经常从 0 开始导致的路由集中。轮转只约束每个实例的发号顺序，重启会重置起点，失败注册也会消耗序号，实际订单分布还取决于用户活跃度。

仅升级用户服务即可启用，所有实例仍须使用不同的 `TICKET_WORKER_ID`。不重写任何历史 ID，也无需改变查询或搬迁历史数据。旧用户的新订单沿用原路由。回滚用户服务会恢复原发号策略，回滚前已创建的账户与订单仍可按原规则访问。实测数据与复现方式见[用户分片分布对照](../performance/user-shard-distribution.md)。

关键点：

1. **订单号自带基因**：`SnowflakeIdGenerator.nextOrderNumber(userId)` 把 `userId % 10000` 拼在订单号末 4 位，
   「按订单号点查」无需额外索引表即可反推分片；支付单号 `P+订单号`、退款单号 `R+订单号` 沿用同一基因，
   支付回调（order_number → pay_bill）不会退化成广播扫描。
2. **唯一索引仍然成立**：`uk_order_number`、`uk_user_client_token`（`user_id + client_token`）、`uk_out_order_no`
   的分片基因一致 ⇒ 同一业务键必落同一物理表，单表唯一索引即全局唯一。
3. **无分片键的 SQL 会广播**：只保留巡检/统计类查询，且都带 `LIMIT`（到期扫描、对账扫描）；在线写路径全部命中分片键。
4. **单库回退**：`--spring.profiles.active=single-db` 关闭分片（`ticket.sharding.enabled=false`），
   走 Spring Boot 默认 Hikari 数据源（`ticket_order`），便于对比排查；单库建表脚本在 `sql/single-db/`（已同步票务单表与通知事件发件箱表）。
5. **事务边界**。ShardingSphere LOCAL 按物理库划分。订单、明细、请求、库存任务和退款台账按相同基因路由。
   票务单表在 `ds_0`。订单和票务之间以任务、行锁和业务号保证最终一致。对 program 的库存预占/释放/确认
   与对 pay 的支付/退款仍是远程操作，由持久任务、重试补偿与对账保证最终一致，不做跨库事务。
6. **实现位置**：公共模块 `ticket-common-sharding`（属性 → YAML 规则 → `DataSource`），
   算法 `CompositeModShardingAlgorithm`；服务侧只维护 `application.yml` 中的库/表清单与分片列。

## 8. 缓存、锁与并发设计

| 场景 | Key | 结构 | TTL | 说明 |
|---|---|---|---|---|
| 节目详情 | `ticket:program:detail:{id}` | String(JSON) | 30min ± 随机 | Caffeine L1 + Redis L2；更新节目时删除并广播失效 |
| 票档列表 | `ticket:program:categories:{id}` | String(JSON) | 10min | 同上 |
| 空值缓存 | `ticket:program:detail:missing:{id}` | String | 60s | 布隆放行但 DB 不存在的 ID，防重复回源 |
| 布隆过滤器 | `ticket:bloom:program` | Bitmap | 不设 | 节目 ID 穿透防护，启动预热，新增节目时写入 |
| 缓存失效广播 | `ticket:cache:evict` | Pub/Sub | — | 消息体 `program:{id}`，各实例收到后清本机 L1 |
| 座位视图 | `ticket:seat:view:{showTimeId}:{categoryId}` | Hash（revision/seats） | 30s | 由 `d_stock_cache_task` 驱动重建，读不到时回源 DB |
| 关单延迟队列 | `ticket:order:delay` | ZSet | — | score=到期时间戳；仅加速，Redis 不可用时 DB 扫描兜底 |
| 余票哈希（兼容保留） | `ticket:stock:{programId}` | Hash | —（当前不维护） | 当前写路径不维护，仅 `StockReconcileJob` 对账时读取；库存权威在 DB |
| 登录会话 | `ticket:user:auth:{userId}:generation`、`:session:{sessionId}` | String | 与 JWT 一致（默认 2h） | 网关用 Lua 比较 generation 与 session |
| 登录失败次数 | `ticket:user:login:fail:{account}` | String | 15min | ≥5 次锁定 15 分钟 |
| 验证码 | `ticket:user:captcha:{captchaId}` | String | 60s | 图形验证码 |
| 接口限流 | `ticket:gateway:limit:{rule}:{identity}` | ZSet | 窗口 | 滑动窗口 Lua；Redis 异常默认 fail-open |
| 两级锁 | `ticket:lock:{业务key}` | String | 租约 | 本地锁先排队，再抢 Redis SET NX PX；定时任务用 `runScheduled` 续期 |
| 未读数广播 | `ticket:notification:unread` | Pub/Sub | — | 通知服务多实例 SSE 广播；消息带实例 ID，本实例回送时忽略 |

并发控制：

- 库存扣减、释放、确认以 MySQL 事务为权威：`StockDbService`、`StockBatchDeductionServiceImpl` 和 `TicketStockTransaction` 按业务使用 `d_stock_reservation` 订单行锁、`d_ticket_category` 条件更新、`d_seat` 条件更新和 `d_stock_log` 幂等流水；节目服务缓存座位视图（30 秒，读不到回源 DB），交易服务用 Redis 短时拦截同座竞争。
- 订单/支付状态更新使用数据库 CAS（`WHERE status = 期望值`）并递增版本；下单幂等用 `d_order_request` 唯一键 + claim 条件更新；同一订单的库存操作由 `d_stock_reservation` 行锁串行化。
- 分布式锁只用于需要“同一业务键串行”的局部场景（节目编辑/上下架、定时任务选主）；下单、取消、支付回调不再依赖分布式锁或 Redis 写库存。
- 缓存更新采用 Cache-Aside：先更新 DB，再删除缓存；缓存三件套：布隆过滤器 + 空值缓存防穿透，本地锁单飞回源防击穿，TTL 抖动防雪崩；多级缓存（Caffeine L1 + Redis L2）通过 Pub/Sub 广播失效。
- 分布式锁为两级：本地 `ReentrantLock` 先排队，减少同机无效 Redis 竞争；Redis 锁带租约，释放用 Lua 校验持有者 token，避免误删；`runScheduled` 定时续期并保留最小间隔。
- 网关限流为滑动窗口（ZSET + Lua），规则从配置读取并按路径匹配，超出限额返回 429 + `Retry-After`，并记录命中指标；Redis 限流异常默认 fail-open。登录态校验依赖 Redis 会话，异常时返回 503，不静默放行。

## 9. 相对早期参考实现的修复清单

| # | 早期参考实现的问题 | Ticket-System 处理 |
|---|---|---|
| 1 | 网关 `skipToken` 语义反向，漏配即匿名 | 显式白名单，默认拒绝；网关剥离外部身份头并签短期令牌 |
| 2 | 请求体验签可被 `no_verify` 绕过 | 删除可绕过开关；用户接口走 JWT + Redis 会话 + 网关签名令牌；渠道验签过滤器已预留，开放 API 路由/控制器尚未落地 |
| 3 | 密码明文、密钥硬编码 | BCrypt 密码；JWT/DB/Redis/内部令牌全部环境变量注入 |
| 4 | 重复下单（幂等是假象） | `d_order_request` 唯一键 + fingerprint + 状态机；FAILED 粘性，换新 token 重下 |
| 5 | 退款不回写订单、不释放库存 | 退款单先落库，成功后通知订单 `markRefunded`（3→4）并经持久化 RELEASE 任务释放库存 |
| 6 | DB 余票异步追平可能永久不一致、缓存回填复活旧值 | 库存权威收敛到 MySQL 条件更新 + `d_stock_log` 幂等流水；Redis 仅视图缓存；三方对账只报告，反向任务只补释放 FAILED 请求 |
| 7 | 延迟关单无 ACK/重试 | DB 到期扫描 + Redis ZSet 双通道 + CAS 关单 + 持久化库存任务 |
| 8 | 交易接口 userId 从请求体取，可伪造 | userId 只来自网关签名令牌验签后的 `UserContext` |
| 9 | 秒杀/演示接口无鉴权 | 所有管理端接口要求 ADMIN 角色 |
| 10 | 分层混乱、Controller 直接操作 Mapper | 业务接口与实现分离，Controller 不直接访问数据库 |

## 10. 部署拓扑

`docker compose` 启动 `mysql`、`redis`、`rabbitmq`、`elasticsearch`、`eureka`、`nacos`，
以及 `gateway`、`user`、`program`、`trade`、`notification`、`pay`、`agent`、`admin` 共 9 个应用容器
（eureka + gateway + 7 个业务/运维服务；原 base-data、mcp、customize、ticket 已合并，Kafka 已移除；
通知中心使用独立的 RabbitMQ 与 `ticket_notification` 库）。
Jaeger 通过 compose 的 `tracing` profile 可选启用。
服务间通过容器名 + Eureka 发现通信；业务端口只经网关 8080 暴露，
各服务接口文档聚合在网关的 `/swagger-ui.html`。详见 `docs/deployment.md`。
