# Ticket-System 架构设计

> 本文是融合项目 `Ticket-System` 的架构基线。实现代码必须遵守本文的模块边界、分层规范与接口契约。
> 数据模型与交易链路规格见 `docs/spec/`，部署方式见 `docs/deployment.md`。

## 1. 设计目标

将票务交易能力与 AI 助手能力整合为一个「票务后端 + AI Agent」项目：

| 能力来源 | 提供的能力 | 在 Ticket-System 中的位置 |
|---|---|---|
| 票务交易后端 | 用户、节目、票档、下单、支付、订单状态流转、缓存与库存并发控制 | `ticket-user/program/order/pay/base-data-service` + `ticket-gateway` |
| AI 助手 | 贴心助手（Function Calling）、规则助手（RAG）、运维助手（MCP 工具）、可观测 | `ticket-agent-service` + `ticket-mcp-server` |

同时修复参考实现在分层、安全、幂等、一致性上的关键缺陷（见第 9 节）。

## 2. 技术栈

| 组件 | 版本 | 说明 |
|---|---|---|
| JDK | 21 (LTS) | Maven `release=21`，容器运行镜像 `eclipse-temurin:21-jre` |
| Spring Boot | 4.2.0 | Spring Cloud 2026.0.0 的 BOM 声明基线，官方矩阵对齐 |
| Spring Cloud | 2026.0.0 | 用户指定；网关 / OpenFeign / LoadBalancer / Eureka / Resilience4j |
| Spring AI | 2.1.0 | 用户指定；ChatClient、Tool Calling、RAG、MCP Server |
| MyBatis-Plus | 3.5.19（spring-boot4-starter） | 分页、乐观锁、逻辑删除 |
| MySQL | 8.4 | 每个服务独立 schema（database-per-service） |
| Redis | 7.4 | 缓存、库存、分布式锁、限流、延迟任务 |
| Kafka | 4.x（KRaft，容器内 3.9.1 兼容） | 下单事件异步落单 `order-create` + 死信 `order-create.DLT` |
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
    GW --> US[ticket-user-service :8091]
    GW --> BD[ticket-base-data-service :8082]
    GW --> PS[ticket-program-service :8083]
    GW --> OS[ticket-order-service :8084]
    GW --> PAY[ticket-pay-service :8085]
    GW --> AG[ticket-agent-service :8086]
    AG --> MCP[ticket-mcp-server :8087]
    AG -->|Function Calling| US
    AG -->|Function Calling| PS
    AG -->|Function Calling| OS
    OS -->|Feign| PS
    OS -->|Feign| US
    OS -->|Feign| PAY
    PAY -->|Feign| OS
    MCP -->|Actuator / DB| US & PS & OS & PAY
    US & BD & PS & OS & PAY & AG & MCP --> MYSQL[(MySQL 8.4)]
    US & PS & OS & PAY & AG --> REDIS[(Redis 7.4)]
    OS -->|order-create 事件| KAFKA[(Kafka)]
    KAFKA -->|异步落单| OS
    PS --> ES[(Elasticsearch 9.4.9)]
    GW & US & BD & PS & OS & PAY & AG & MCP --> EUR[Eureka]
    GW & US & BD & PS & OS & PAY & AG & MCP --> NACOS[Nacos 配置中心]
```

设计原则：

1. **database-per-service**：服务只能访问自己的库，跨服务数据通过 API 获取，禁止跨库 JOIN。
2. **同步扣库存、异步落库**：库存扣减必须同步拿到结果（决定是否成单），订单落库走 Kafka 异步，
   请求线程只等 broker ack；事件先写 `d_order_event` 发件箱再投递，由巡检任务重投、超时判死并补偿，
   支付/关单/取消通过显式补偿与对账表保证最终一致。
3. **网关统一入口**：鉴权、traceId、限流、CORS 只在网关做一次；下游信任网关注入的 Header。
4. **分层依赖单向**：`interfaces → application → domain ← infrastructure`，禁止反向依赖与跨层调用。
5. **配置中心非强依赖**：可调参数放 Nacos 并支持热更新，但所有 `spring.config.import` 都写
   `optional:`，Nacos 不可用时用本地 `application.yml` 正常启动；密钥类配置仍走环境变量。

## 4. 模块划分

```
Ticket-System
├── ticket-framework/                 # 可复用基础组件（自动被业务服务扫描 com.ticket.common）
│   ├── ticket-common-core            # Result/错误码/异常/雪花 ID/用户上下文/常量
│   ├── ticket-common-config          # Nacos 配置中心客户端（ConfigData + 热更新，见 ADR-0002）
│   ├── ticket-common-web             # 全局异常、traceId 过滤器、响应 traceId、Feign 透传
│   ├── ticket-common-mybatis         # MyBatis-Plus 插件、BasePO、审计字段自动填充
│   ├── ticket-common-redis           # 分布式锁、Lua 执行器、固定窗口限流
│   └── ticket-common-security        # JWT 签发/校验、BCrypt 密码编码器
├── ticket-api/                       # 服务间契约：Feign 客户端 + 传输 DTO/枚举
│   ├── ticket-user-api
│   ├── ticket-base-data-api
│   ├── ticket-program-api
│   ├── ticket-order-api
│   └── ticket-pay-api
├── ticket-services/                  # 可独立部署的 Spring Boot 应用
│   ├── ticket-gateway                # 8080 网关（WebFlux）
│   ├── ticket-user-service           # 8091 用户/登录/购票人（8081 常被占用）
│   ├── ticket-base-data-service      # 8082 地区/渠道
│   ├── ticket-program-service        # 8083 节目/分组/场次/票档/库存
│   ├── ticket-order-service          # 8084 订单/关单
│   ├── ticket-pay-service            # 8085 支付/退款
│   ├── ticket-agent-service          # 8086 AI 助手（Spring AI）
│   ├── ticket-customize-service      # 8090 限流规则（写库 → Redis → 网关热加载）
│   ├── ticket-mcp-server             # 8087 MCP 工具服务
│   └── ticket-admin-service          # 10082 监控中心（Eureka + actuator 聚合，自研）
├── frontend/                         # Vue 3 + Vite 前端
├── sql/                              # 初始化脚本
├── docker/                           # Dockerfile 与 docker-compose.yml
└── docs/                             # 规格、架构、部署文档
```

## 5. 分层规范（每个业务服务内部）

以 `ticket-program-service` 为例：

```
com.ticket.program
├── ProgramApplication.java           # 启动类：扫描 com.ticket.program + com.ticket.common + Feign API
├── interfaces/                       # 接口层（入参校验、协议转换，禁止写业务逻辑）
│   ├── rest/ProgramController.java
│   ├── dto/ProgramDetailResponse.java
│   └── assembler/ProgramAssembler.java
├── application/                      # 应用层（用例编排、事务边界）
│   ├── ProgramQueryService.java
│   ├── StockApplicationService.java
│   └── command/...
├── domain/                           # 领域层（领域模型与规则，不依赖 Spring / MyBatis）
│   ├── model/Program.java
│   ├── model/TicketCategory.java
│   ├── repository/ProgramRepository.java
│   └── service/StockDomainService.java
└── infrastructure/                   # 基础设施层（实现领域仓储/缓存/远程调用）
    ├── persistence/po/ProgramPO.java
    ├── persistence/mapper/ProgramMapper.java
    ├── persistence/ProgramRepositoryImpl.java
    ├── cache/ProgramCacheRepository.java
    └── config/ProgramConfig.java
```

硬性约束：

- `interfaces` 只能依赖 `application` 与 `domain` 的只读模型；Controller 禁止注入 Mapper。
- `application` 负责 `@Transactional`；领域层不出现 Spring 注解（`@Service` 只在应用层）。
- `infrastructure` 实现 `domain.repository` 接口；PO 与领域模型分离，转换放在仓储实现内。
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
    C->>G: POST /api/user/auth/login
    G->>U: 转发（白名单）
    U->>U: BCrypt 校验密码 + 登录失败次数限制
    U->>R: 写入登录会话 ticket:user:login:{id}
    U-->>C: Result{token}
    C->>G: 业务请求 Authorization: Bearer token
    G->>G: 校验 JWT（签名/过期）
    G->>G: 注入 X-User-Id / X-User-Role / X-Trace-Id
    G->>U: 转发
```

- 网关白名单：`/api/user/auth/**`、`/api/base-data/areas/**`、`/api/program/**`（GET）等。
- 下游服务不校验 JWT，只信任网关 Header；`/internal/**` 只允许服务间调用（Docker 网络内），
  并校验 `X-Internal-Token`（环境变量 `TICKET_INTERNAL_TOKEN`）。

### 6.2 下单（核心并发链路，V4 异步落单）

```mermaid
sequenceDiagram
    participant C as 客户端
    participant O as 订单服务（请求线程）
    participant P as 节目服务
    participant R as Redis
    participant K as Kafka
    participant W as 订单服务（消费线程）
    participant DB as MySQL
    C->>O: POST /api/order/orders {programId,categoryId,quantity,ticketUserIds,clientToken}
    O->>R: SETNX 幂等键 ticket:order:client:{clientToken}
    O->>P: Feign 扣减库存（Lua 原子）
    P->>R: 余票 HINCRBY -N / 校验
    P-->>O: 单价 + 总额 + 剩余库存
    O->>K: 发送 order-create（key=订单号，acks=all）
    K-->>O: broker ack（只等这一步）
    O-->>C: 订单号 + pending 标记
    K->>W: 投递 order-create
    W->>DB: 事务写入 d_order + d_order_item + d_order_ticket_user
    W->>R: ZADD 延迟关单队列（10 分钟）
    W-->>K: 按记录提交位点
```

- **异步落单（V4）**：请求线程只做「校验 + 扣库存 + 发消息」，落库交给消费者；`KafkaTemplate.send().get(3s)`
  拿到 broker ack 即返回，DB 写延迟不再占用请求线程。
- **读己之写**：返回前最多等 `ticket.order.async.confirm-timeout-ms`（默认 200ms）轮询一次订单；
  查不到就返回 `pending=true`，客户端轮询 `GET /order/orders/{orderNumber}`，避免"下单成功却查不到"的长期误解。
- **降级**：Kafka 不可达 / 发送超时 → 自动同步落库（行为退化为改造前），下单功能不被消息队列拖垮。
- **幂等**：`clientToken` → Redis `SETNX`（30 分钟）+ `d_order.client_token` 唯一索引双保险；消费者按订单号查重，
  Kafka 至少一次投递不会写出重复订单。
- **延迟判废**：事件里带 `createdAt`，消费时若已滞后超过 `stale-threshold-ms`（默认 5s），说明积压期间库存极可能被抢走，
  直接落「已取消」并释放库存，避免"付了钱没有票"。
- **死信补偿**：消费异常重试 2 次（间隔 500ms）仍失败 → 投递 `<topic>.DLT`，死信监听器释放库存 + 释放幂等键并告警；
  释放失败由节目服务的库存对账任务兜底。
- **防超卖**：库存扣减只在节目服务内、由 Lua 原子完成；订单服务不直接改库存。
- **超时关单**：消费落库成功后写 Redis ZSet 延迟队列 + 定时扫描（每 10 秒），取消时 CAS 更新状态并释放库存。
- **对账**：`d_stock_log` 记录每次扣减/释放；节目服务提供对账任务，把 Redis 余票与 DB 余票差异落库告警。

### 6.3 支付

1. 订单服务 `POST /api/order/orders/{orderNumber}/pay` → Feign 调用支付服务创建支付单（按 `orderNumber` 幂等）。
2. 支付渠道抽象为 `PaymentChannel` 接口：`MOCK`（默认，本地演示）与 `ALIPAY`（配置开启，RSA2 验签）。
3. 回调：支付服务 `POST /api/pay/callback/{channel}` → 校验签名/金额 → 更新支付单（CAS）→ Feign 通知订单服务 `markPaid` → 订单状态 1→3。
4. 退款：`POST /api/pay/refunds` → 更新支付单 3→4 → Feign 通知订单服务 `markRefunded`（订单 3→4）并在订单服务内部释放库存。
5. 所有状态更新使用 `UPDATE ... WHERE status = #{expected}` 的 CAS，保证重复回调不产生副作用。

### 6.4 选座下单

```mermaid
sequenceDiagram
    participant C as 客户端
    participant O as 订单服务
    participant P as 节目服务
    participant R as Redis
    C->>O: POST /api/order/orders {seatMode:SPECIFIC, seatNos:[...]}
    O->>P: Feign 扣减库存（带座位移交）
    P->>P: 懒生成座位布局（d_seat）并回填三 Hash
    P->>R: seat_deduct.lua：校验余票/座位 → 扣余票 → 未售Hash→锁定Hash
    P->>P: DB 事务：票档余量 CAS + d_seat 锁定 + d_stock_log
    P-->>O: 座位快照 + 余票
    O->>O: 订单落库（tickets 带真实座位）
    Note over O: 支付成功 → confirmSeats：锁定Hash→已售Hash<br/>取消/超时/退款 → seat_release.lua：回退未售+余票
```

- 座位图：`GET /api/program/programs/{id}/seat-map?categoryId=`
- 详细设计（三 Hash、Lua、状态机、一致性）见 `03-seat-selection.md`。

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
    A -->|assistant| T1[Function Calling 工具: 节目搜索/详情/票档/下单]
    A -->|rule| RAG[RAG: Markdown 规则库 → 向量检索 → 拼 context]
    A -->|ops| T2[运维工具: 日志查询 / JVM 指标]
    AG --> HIST[(d_chat_history)]
    AG --> TRACE[(d_ai_trace)]
```

- 模型通过 OpenAI 兼容协议接入（DeepSeek/百炼/OpenAI 任一），配置项：`AI_BASE_URL`/`AI_API_KEY`/`AI_MODEL`。
- 未配置 API Key 时服务可正常启动，聊天接口返回明确中文提示；RAG 降级为关键词检索。
- 工具调用使用 Spring AI 2.1 的 `@Tool` + `ChatClient.prompt().tools(...)`。
- 规则知识库：启动时加载 `resources/knowledge/*.md`，分块后写入内存 `SimpleVectorStore`；
  向量化依赖 Embedding 模型，未配置时走关键词匹配，保证离线可用。
- 会话历史自研表 `d_chat_history`（不依赖 Spring AI 的 Session/ChatMemory，避免 2.1 迁移期的表结构问题），
  每轮取最近 N 条消息拼入 Prompt。
- 可观测：每次调用记录模型、tokens、耗时、成功/失败到 `d_ai_trace`，提供统计接口。

## 7. 数据设计

每个服务独立数据库，统一使用雪花 ID（应用层生成），审计字段 `create_time/update_time/deleted`。

| 数据库 | 表 | 说明 |
|---|---|---|
| `ticket_user` | `d_user` | 用户（mobile/email 唯一，BCrypt 密码） |
| | `d_ticket_user` | 购票人（按 user_id 索引） |
| `ticket_base_data` | `d_area` | 地区树（parent_id + type） |
| | `d_channel` | 渠道配置（code 唯一；密钥加密/环境变量注入） |
| `ticket_program` | `d_program` | 节目（状态、开演时间、城市/场馆） |
| | `d_ticket_category` | 票档（价格、总库存、DB 余量、version 乐观锁） |
| | `d_seat` | 座位（program_id+seat_no 唯一，sell_status 0未售/1锁定/2已售，order_number 归属） |
| | `d_stock_log` | 库存扣减/释放流水（order_number+type 唯一，记录 seat_mode/seat_info） |
| `ticket_order` | `d_order` | 订单（order_number 唯一、client_token 唯一、状态、version；**分片，见 7.1**） |
| | `d_order_item` | 票档明细快照（分片） |
| | `d_order_ticket_user` | 购票人快照（分片） |
| `ticket_pay` | `d_pay_bill` | 支付单（out_order_no 唯一、渠道、状态；**分片，见 7.1**） |
| | `d_refund_bill` | 退款单（out_order_no 唯一；分片） |
| `ticket_agent` | `d_chat_session` | 会话（chat_id 唯一） |
| | `d_chat_history` | 消息（chat_id + 时间索引） |
| | `d_ai_trace` | AI 调用链路（trace_id、tokens、耗时） |
| | `d_operation_log` | 业务操作日志（供运维助手查询，service/level/trace_id 索引） |

索引原则：唯一业务键建唯一索引；列表查询按 `(user_id, create_time)`、`(status, create_time)` 建组合索引；
禁止在 SQL 中使用 `SELECT *` 与无分页的全表查询。

### 7.1 订单与支付的分库分表（ShardingSphere-JDBC 5.5.3）

**为什么只分订单与支付**：订单主表是唯一随交易量线性增长、且写多读多的表，支付单/退款单与订单 1:1。
用户表的访问是「按 mobile 登录 + 按 id 查资料」两个点查，分片后每次请求会被放大成 2~4 次跨库查询，
而且 `uk_mobile` 无法跨分片保证唯一（注册并发会写出重复账号）；节目表以 ES/缓存读为主、数据量小，分片收益为负。
所以用户库与节目库保持单库，订单库、支付库做分库分表。

| 逻辑表 | 物理拓扑 | 分片键 | 路由算法 |
|---|---|---|---|
| `d_order` | 2 库 × 4 表（`ticket_order_0/1` × `d_order_0..3`） | `user_id`、`order_number` | 基因 = 末 4 位；表 = 基因 % 4，库 = (基因 / 4) % 2 |
| `d_order_item` | 2 库 × 4 表 | `order_number` | 同上（基因相同 ⇒ 与主表物理同位） |
| `d_order_ticket_user` | 2 库 × 4 表 | `order_number` | 同上 |
| `d_pay_bill` | 2 库 × 2 表（`ticket_pay_0/1` × `d_pay_bill_0..1`） | `order_number`、`out_order_no` | 表 = 基因 % 2，库 = (基因 / 2) % 2 |
| `d_refund_bill` | 2 库 × 2 表 | `order_number`、`out_order_no` | 同上 |

关键点：

1. **订单号自带基因**：`SnowflakeIdGenerator.nextOrderNumber(userId)` 把 `userId % 10000` 拼在订单号末 4 位，
   「按订单号点查」无需额外索引表即可反推分片；支付单号 `P+订单号`、退款单号 `R+订单号` 沿用同一基因，
   支付回调（order_number → pay_bill）不会退化成广播扫描。
2. **唯一索引仍然成立**：`uk_order_number`、`uk_client_token`（查询时带 `user_id`）、`uk_out_order_no`
   的分片基因一致 ⇒ 同一业务键必落同一物理表，单表唯一索引即全局唯一。
3. **无分片键的 SQL 会广播**：只保留统计/运维类查询，且都带 `LIMIT`；在线写路径全部命中分片键。
4. **单库回退**：`--spring.profiles.active=single-db` 关闭分片（`ticket.sharding.enabled=false`），
   走 Spring Boot 默认 Hikari 数据源，便于对比排查；单库建表脚本在 `sql/single-db/`。
5. **事务边界**：ShardingSphere 默认本地事务；一次下单只写一个分片（主表+明细+快照同库同表组），
   不需要分布式事务；跨分片写只出现在运维脚本里，不在在线链路中。
6. **实现位置**：公共模块 `ticket-common-sharding`（属性 → YAML 规则 → `DataSource`），
   算法 `CompositeModShardingAlgorithm`；服务侧只改 `application.yml` 与一处 `client_token` 查询条件。

## 8. 缓存与并发设计

| 场景 | Key | 结构 | TTL | 说明 |
|---|---|---|---|---|
| 节目详情 | `ticket:program:detail:{id}` | String(JSON) | 30min ± 随机 | 更新节目时删除 |
| 票档列表 | `ticket:program:categories:{id}` | String(JSON) | 10min | 更新票档时删除 |
| 余票 | `ticket:stock:{programId}:{categoryId}` | Hash | 到开演 | field=categoryId，value=余票 |
| 未售座位 | `ticket:seat:{programId}:{categoryId}:unsold` | Hash | 到开演 | field=seatNo，value=座位信息 |
| 锁定座位 | `ticket:seat:{programId}:{categoryId}:locked` | Hash | 到开演 | value=`orderNumber|座位信息` |
| 已售座位 | `ticket:seat:{programId}:{categoryId}:sold` | Hash | 到开演 | value=`orderNumber|座位信息` |
| 库存预扣流水 | `ticket:stock:deduct:{orderNumber}` | String | 24h | 释放时校验存在，保证幂等 |
| 下单幂等 | `ticket:order:client:{clientToken}` | String | 30min | SETNX |
| 关单延迟队列 | `ticket:order:delay` | ZSet | — | score=到期时间戳 |
| 登录会话 | `ticket:user:login:{id}` | String | 2h | 网关可据此强制下线 |
| 登录失败次数 | `ticket:user:login:fail:{mobile}` | String | 15min | ≥5 次锁定 15 分钟 |
| 空值缓存 | `ticket:program:detail:missing:{id}` | String | 60s | 布隆放行但 DB 不存在的 ID，防重复回源 |
| 布隆过滤器 | `ticket:bloom:program` | Bitmap | 不设 | 节目 ID 穿透防护，启动预热，新增节目时写入 |
| 缓存失效广播 | `ticket:cache:evict` | Pub/Sub | — | 消息体 `program:{id}`，各实例收到后清本机 L1 |
| 接口限流 | `ticket:gateway:limit:{rule}:{user\|ip}` | ZSet | 窗口 | 滑动窗口 Lua：清理过期 → 计数 → 写入成员 |
| 两级锁 | `ticket:lock:{业务key}` | String | 租约 | 本地锁先排队，再抢 Redis SET NX PX |

并发控制：

- 库存扣减与释放全部通过 Lua 保证原子性；Redis 是扣减权威，DB 余量用于对账与展示兜底。
- 订单状态更新使用数据库 CAS（`WHERE status = 期望值`）；分布式锁用于下单/取消/节目编辑/座位布局/支付回调等“同一业务键必须串行”的场景。
- 缓存更新采用 Cache-Aside：先更新 DB，再删除缓存；库存缓存不设置“读时回填”，防止旧值复活。
- 缓存三件套：布隆过滤器 + 空值缓存防穿透，本地锁单飞回源防击穿，TTL 抖动 + 开演时间相关 TTL 防雪崩；
  多级缓存（Caffeine L1 + Redis L2）通过 Pub/Sub 广播失效，把跨实例脏读收敛到一个消息往返。
- 分布式锁为两级：本地 `ReentrantLock` 先排队，减少同机无效 Redis 竞争；Redis 锁带租约，释放用 Lua 校验持有者 token，避免误删。
- 网关限流为滑动窗口（ZSET + Lua），规则从配置读取并按路径匹配，超出限额返回 429 + `Retry-After`，并记录命中指标。

## 9. 相对参考实现的修复清单

| # | 参考实现的问题 | Ticket-System 处理 |
|---|---|---|
| 1 | 网关 `skipToken` 语义反向，漏配即匿名 | 显式 `permitAll` 白名单，默认拒绝 |
| 2 | 请求体验签可被 `no_verify` 绕过 | 只保留 JWT 鉴权 + 内部令牌，删除可绕过开关 |
| 3 | 密码明文、密钥硬编码 | BCrypt 密码；JWT/DB/Redis/内部令牌全部环境变量注入 |
| 4 | 重复下单（幂等是假象） | `clientToken` + Redis SETNX + DB 唯一索引 |
| 5 | 退款不回写订单、不释放库存 | 支付服务 → 订单服务 `markRefunded` → 释放库存，状态机显式校验 |
| 6 | DB 余票异步追平可能永久不一致、缓存回填复活旧值 | 扣减流水 + 对账任务；缓存只删不读回填 |
| 7 | 延迟关单无 ACK/重试 | Redis ZSet + 定时扫描 + CAS 取消，失败可重试 |
| 8 | 交易接口 userId 从请求体取，可伪造 | userId 只来自网关 Header |
| 9 | 秒杀/演示接口无鉴权 | 所有管理端接口要求 ADMIN 角色 |
| 10 | 分层混乱、Controller 直接操作 Mapper | 四层架构 + 依赖方向约束 |

## 10. 部署拓扑

`docker compose` 一键启动：`mysql`、`redis`、`eureka`、`gateway` 与 7 个业务服务。
服务间通过容器名 + Eureka 发现通信；对外只暴露网关 8080 与各服务 Swagger（可选）。
详见 `docs/deployment.md`。
