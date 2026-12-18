# Ticket-System

**演出票务后端 + AI Agent。提供可复现的压测/故障演练工具与 41 题 RAG 离线评测基线。**

[快速开始](#快速开始) · [压测实测](docs/performance.md) · [故障演练](docs/chaos.md) · [AI 评测基线](docs/ai-eval.md) · [CI 检查](https://github.com/Macrus-ma/Ticket-System/actions/workflows/ci.yml)

## 架构概览

```mermaid
flowchart LR
    UI["Vue 3 前端"] --> Gateway["统一网关"]

    Gateway --> Order["订单服务"]
    Gateway --> Pay["支付服务"]
    Gateway --> Ticket["票务服务"]
    Order -->|"预占与回补"| Program["节目与场次库存"]
    Program --> MySQL[("MySQL")]
    Order --> MySQL
    Program --> Redis[("Redis 缓存")]
    Order -->|"发件箱投递"| Kafka[("Kafka")]
    Kafka -->|"异步建单"| Order
    Kafka -->|"支付成功出票"| Ticket
    Pay -->|"支付与退款回写"| Order
    Ticket -->|"退款/改签/核销"| Order
    Ticket -->|"按票释放与占座"| Program
    Ticket -->|"票级部分退款"| Pay

    Gateway --> Agent["AI Agent"]
    Agent -->|"查票"| Program
    Agent -->|"购票与查单"| Order
    Agent -->|"规则检索"| RAG["RAG 知识库"]
    Agent -->|"日志与指标"| MCP["MCP 工具"]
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
| 注册中心 | Eureka（Spring Cloud Netflix） |
| 配置中心 | Nacos 2.5.2（`spring.config.import=nacos:` + 热更新，见 [ADR-0002](docs/adr/0002-nacos-config-center.md)） |
| 消息队列 | Kafka（下单事件 `order-create`，异步落单 + 死信补偿） |
| 分库分表 | ShardingSphere-JDBC 5.5.3（订单 2 库 × 4 表、支付 2 库 × 2 表） |
| 向量检索 | Spring AI `SimpleVectorStore` + 可插拔 Embedding（本地哈希 / OpenAI 兼容 `text-embedding-v3`） |
| 网关 | Spring Cloud Gateway (WebFlux) |
| 文档 | springdoc-openapi 3.2.1 |

> 版本矩阵（已对齐）：Spring Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring AI 2.1.0。
> Cloud 2026.0.0 的 BOM 明确声明 `spring-boot.version=4.2.0`，其兼容性校验器默认只接受 Boot 4.2；
> 因此**不需要**关闭 `spring.cloud.compatibility-verifier`。版本漂移检查见 `tools/ci/verify-matrix.ps1`，
> 决策记录见 [版本矩阵 ADR](docs/adr/0001-version-matrix.md)。

## 架构

```
前端（frontend/ Vue 3 + Vite）
   │
   ▼
ticket-gateway :8080   JWT 鉴权 / 滑动窗口限流 / traceId / 路由（渠道验签预留）
   ├── ticket-user-service        :8091  用户、手机/邮箱登录、渠道登录、购票人
   ├── ticket-base-data-service   :8082  地区树、渠道配置（签名公钥）
   ├── ticket-program-service     :8083  节目、分组、场次、票档、库存、Elasticsearch 搜索
   ├── ticket-order-service       :8084  订单、状态机、超时关单、发件箱
   ├── ticket-pay-service         :8085  支付单、Mock 渠道、退款（支付宝占位未接入）
   ├── ticket-ticket-service      :8088  实名限购/风控、支付出票与票夹、按票退改、实名核销
   ├── ticket-agent-service       :8086  AI 助手（Function Calling / RAG / 运维 / MCP）
   ├── ticket-customize-service   :8090  限流规则（写库 → Redis → 网关热加载）
   └── ticket-mcp-server          :8087  MCP 工具服务（指标 / 日志）
ticket-admin-service :10082  监控中心（自研：Eureka + actuator 聚合 + 告警）
Eureka :8761    Nacos :8848（配置中心）    MySQL :3306    Redis :6379    Elasticsearch :9200
```

每个业务服务内部采用四层架构：
`interfaces（接口）→ application（用例）→ domain（领域）← infrastructure（基础设施）`，
依赖方向单向，Controller 不碰 Mapper，领域层不依赖 Spring。

详细设计见：
- [架构设计](docs/architecture/01-architecture-design.md)
- [服务实现规格](docs/architecture/02-service-spec.md)
- [座位图选座设计](docs/architecture/03-seat-selection.md)
- [Elasticsearch 搜索设计](docs/architecture/04-elasticsearch-search.md)
- [部署与冒烟测试](docs/deployment.md)
- [统一接口文档](docs/api-docs.md)
- [版本矩阵决策（ADR-0001）](docs/adr/0001-version-matrix.md)
- [Nacos 配置中心决策（ADR-0002）](docs/adr/0002-nacos-config-center.md)
- [从零构建学习指南](docs/learning-guide.md)（学习路线、顺序、源码地图与自测题）

## 快速开始

前置：JDK 21、Maven 3.9+、Docker Desktop。Windows 本地脚本读取 `TICKET_JAVA_HOME` 或 `JAVA_HOME`。

已有 Docker 部署更新代码时，按[已有部署更新](docs/deployment.md#已有部署更新)重新打包并替换应用容器。该流程保留中间件容器和数据卷，并提供已有数据库的限流规则升级命令。下面的一键脚本用于首次启动。

```powershell
# 1. 准备环境变量（首次）
copy docker\.env.example docker\.env
notepad docker\.env    # 填写 MySQL/Redis 密码、JWT_SECRET、DATA_KEY、TICKET_ID_HMAC_KEY、TICKET_QR_SIGNING_KEY（AI Key 可选）

# 2. 一键打包 + 构建镜像 + 启动
.\docker\build-and-run.ps1
```

不用 Docker 时（本机已有 MySQL 8.4 + Redis 7.4，不需要 Docker Desktop）：

```powershell
copy docker\.env.example docker\.env    # 首次，填写 MySQL/Redis 密码和密钥
.\docker\start-local.ps1                # 先增量 mvn install，再启动 12 个后端进程并轮询健康状态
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

本地开发（不用 Docker）的启动顺序、环境变量与接口冒烟命令见 [docs/deployment.md](docs/deployment.md)。

## 功能

### 票务

- 用户：注册（手机号需图形验证码；邮箱注册当前不强制验证码）、登录（JWT + 失败锁定，支持手机号或邮箱；浏览器走 `browser-login` 的 HttpOnly Cookie，脚本用 `/login` 返回的 Bearer token）、渠道登录（`channelCode` 校验渠道可用）、退出、个人资料、购票人管理（证件号 AES-GCM 加密）
- 节目：城市/分类/关键字分页检索、详情、票档、管理端上下架；节目分组与演出场次（一个节目多场演出，后端接口支持维护；当前前端管理页暂无场次维护入口，票档在编辑页只读）
- 渠道验签（预留）：网关已实现 `/api/open/**` 的 `X-Channel-Code/X-Timestamp/X-Nonce/X-Sign`（SHA256withRSA）验签、时间窗与 nonce 防重放，渠道公钥由 base-data 维护并缓存到 Redis Hash（`ticket:basedata:channel`）。当前仓库未发现 `/api/open/**` 的控制器或网关路由，开放 API 尚未落地，仅过滤器与单测可用
- 搜索：Elasticsearch 9.4.9 中文检索（cjk 分词）优先，索引启动自动重建、管理端实时同步，ES 故障自动降级 MySQL
- 缓存治理：节目 ID 布隆过滤器 + 空值缓存防穿透，本地单飞回源防击穿，详情 TTL 随机抖动防雪崩；节目详情/票档 Caffeine L1 + Redis L2，管理端写库后 Redis Pub/Sub 广播让各实例清本机 L1
- 分布式锁：节目编辑和上下架等流程使用 `@DistributedLock`。下单、库存和支付状态流转通过数据库事务、唯一键及条件更新并发控制。
- 网关限流：滑动窗口（Redis ZSET + Lua）替代固定窗口，规则化配置（路径 → 维度/限额/窗口），支持用户/IP/AUTO 维度、`Retry-After` 响应头与命中指标
- 场次与选座：票档、余票、座位按场次隔离。指定座与自动配座走同一个库存事务，Redis 异步刷新座位图。
- 库存：MySQL 原子更新票档、座位和库存流水。关闭、支付与退款通过持久任务确认座位或释放库存，库存流水支持反向对账。
- 实名限购与风控：下单准入按账号/证件每场额度原子预占（默认每账号 6 张、每证件 1 张，支持节目覆盖）；风控规则与黑名单命中时要求图形验证码或拒绝，决策审计落库，未知设备通过 `X-Device-Id` 参与风控。
- 出票与票夹：支付成功事件 `order-paid` 幂等出票，定时补票兜底、出票超时自动整单退款；电子票支持签名二维码、票码与票面详情，出票、退款、改签都按业务号幂等。
- 按票退改：按票退票手续费（≥7 天 0%、48 小时至 7 天 10%、不足 48 小时 30%，开演前 2 小时截止）、同价改签（同节目/同票档名/同价格、每票一次），库存、限购额度与订单退款台账分步补偿重试；退款中与改签中互斥。
- 实名核销：`CHECKER` 核销员与管理员角色，按节目/场次授权；开演前 2 小时至开演后 30 分钟窗口，核验姓名与证件后 4 位，条件更新防重复核销，成功/失败均写入审计；管理员可在开演前且核销后 30 分钟内撤销核销（不恢复额度）。
- 用户角色与运营台：管理员可搜索用户并调整 `USER/CHECKER/ADMIN` 角色（角色变更撤销会话）；前端提供票夹、核销扫码台与票务管理页（限购/风控/黑名单/补票/核销员授权/用户角色）。
- 订单：下单幂等（clientToken）、订单列表/详情、取消、支付状态轮询、10 分钟超时自动关单
- 支付单按订单号幂等创建。支付侧支持同一订单多笔票级部分退款：票务服务按 `refundRequestNo` 发起，按订单累计处理中+成功金额不得超过实付，路由按退款请求号分片；旧的整单退款 `POST /api/pay/refunds` 仅 ADMIN 可用于无票历史订单，已出票订单必须走票务退票流程。退款申请先落库，渠道结果和订单同步独立重试；支付/退款成功后的订单回写通知落在 `d_pay_order_notification` 并由定时任务重试。**当前仅 Mock 渠道可用**：Mock 渠道与 Mock 回调只在 `local`/`test` profile 注册，本地与 Compose 脚本默认以 `local` 启动支付服务；`AlipayPaymentChannel` 是占位实现（默认关闭，创建/退款明确报未接入），真实支付宝支付尚未接入。
- 分库分表：订单库 2 库 × 4 表、支付库 2 库 × 2 表（ShardingSphere-JDBC 5.5.3）；分片基因取自订单号末 4 位（`user_id % 10000`），按用户查与按订单号查路由到同一分片；`single-db` profile 可回退单库对比排查
- 异步落单：先持久化下单请求并分配订单号，再预占库存。客户端通过 `pending` 和 `failureCode` 查询结果，Kafka 故障使用同一个建单处理器完成降级。
- 发件箱（Outbox）：库存确认后，同分片事务更新下单请求并写 `d_order_event`。消费与判死竞争同一条持久状态，晚到消息无法复活已补偿订单。

### AI Agent（Spring AI 2.1）

- **贴心助手**：Function Calling 查询节目/票档、创建订单、查询最新订单
- **规则助手**：RAG v2 —— 向量（SimpleVectorStore + embedding）+ 关键词双路召回、RRF 融合、覆盖率重排；未配置 AI Key 时仍用本地哈希 embedding 做混合检索并返回命中原文与引用来源，只有 `RAG_VERSION<2`、向量索引未就绪或向量检索异常时才退回纯关键词
- **运维助手**：优先通过 MCP 客户端调用 `ticket-mcp-server` 暴露的工具（Streamable HTTP；服务列表、健康、JVM/GC/线程/CPU 指标、日志检索含按 traceId 查询）；MCP 不可用时降级为本地 OpsTools（服务列表、服务健康、JVM 内存、业务操作日志、AI 调用链路）；`/api/agent/observability/mcp` 可查连接状态
- **多模型切换**：`/api/agent/models` 列出可用模型，请求体 `model` 字段切换（DeepSeek / 千问等 OpenAI 兼容端点），不可用模型自动回退默认
- 会话历史、调用链路（tokens/耗时/成功率）持久化与统计接口
- 未配置 AI Key 时服务可正常启动：规则助手仍走 RAG v2（本地哈希 embedding）返回命中原文与引用；贴心/运维助手返回「AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。」

### 治理与监控

- **配置中心**：Nacos（`ticket-framework/ticket-common-config` 自定义 ConfigData 客户端）；`ticket-common.yml` + `<服务名>.yml` 两级 dataId，启动拉取、运行期热更新（`@ConfigurationProperties` 自动重绑、`@RefreshScope` 刷新），Nacos 不可用时自动降级本地配置；默认配置在 `docker/nacos/config/` 版本化，`tools/nacos/seed-config.ps1` 一键发布
- **限流规则服务**：`ticket-customize-service` 管理限流规则（路径/维度/限额/窗口/优先级），写库后同步 Redis Hash 并递增版本号；网关轮询版本热加载，无动态规则时回退 yml 静态规则
- **监控中心**：`ticket-admin-service`（:10082，自研）从 Eureka 拉服务实例并聚合 `/actuator/health`、内存/CPU 指标，内嵌仪表盘自动刷新，异常实例可推送钉钉/企业微信 webhook
- **前端**：`frontend/`（Vue 3 + Vite）覆盖登录注册、节目/场次/选座下单（含风控图形验证码挑战）、订单与 Mock 支付、我的票夹（二维码/按票退票/同价改签）、核销扫码台、票务管理页（限购/风控/黑名单/补票/核销员授权/用户角色）、AI 三助手 SSE、原管理端（节目/ES/限流规则/渠道）、监控中心入口

### 深度验证（可测量、可故障、可演进）

> 不满足于“能跑”：关键链路要能给出**指标、故障证据和评测基线**。

- **三方对账（库存-订单-支付）**：`d_reconcile_record` 落库 + `POST /api/order/admin/reconcile` 手动扫描 + 每 30 分钟定时任务；主对账 6 类 finding（缺扣减/缺释放/缺支付单/支付状态不一致/金额不一致/UNKNOWN）分级报告，跨服务查询失败降级为 UNKNOWN 不中断扫描；反向对账任务另有 `ORPHAN_DEDUCT`（见 `ReverseStockReconcileJob`）；指标 `ticket.order.reconcile.findings{type,severity}`
- **压测与故障注入**：`tools/loadtest/LoadTest.java`（零依赖，read-programs / order-create / mixed，p50/p95/p99 + 业务码分类）、`tools/loadtest/start-chain.ps1`（全量/降级两种启动形态）与 `tools/chaos/` 故障脚本；`tools/chaos/assert-consistency.ps1` 可单独跑一致性断言（不依赖 Docker）。历史实测数字、口径及限制以 [性能实测](docs/performance.md)、[故障演练](docs/chaos.md) 为准（按日期标注，不作为当前版本验收）
- **监控深化**：指标历史环形缓冲（每实例 720 点）、`/api/admin/monitor/history`、`/api/admin/monitor/business`、`/api/admin/monitor/alerts`；告警状态机（DOWN 只发一次、恢复通知、持续异常不刷屏、实例消失不误报），仪表盘含内存/CPU 走势、告警表与业务指标折线
- **AI 深度**：41 题 RAG 离线评测（`POST /api/agent/admin/rag/eval` 与可重复执行的 `RagBaselineEvalTest`；2026-12-18 本地哈希 embedding 基线 Recall@3=0.9837 / MRR=0.9878，k=1 时 Recall=0.9268，41 题覆盖按票退票、同价改签、转赠限制与实名核销，复现命令与口径见 [AI 评测基线](docs/ai-eval.md)）、真实 embedding 评测（`RagEmbeddingEvalTest`，接 text-embedding-v3 同口径重跑）与拒答率/幻觉率三分类评测（`POST /api/agent/admin/rag/answer-quality`）、多轮查询改写、回答引用来源、prompt 注入防护与 PII 脱敏、工具调用审计（`d_operation_log`）、模型失败熔断（3 次失败/30s 冷却/半开探测）
- **业务指标**：`ticket.order.create{result}`、`ticket.stock.deduct{result}`、`ticket.stock.release{result}`、`ticket.ai.chat{result}`、`ticket.ai.tokens`、`ticket.ai.circuit`

## 安全说明

- 密码、用户 JWT 密钥和数据加密密钥通过环境变量注入。内部 REST 调用按服务签发 60 秒 JWT，私钥单独挂载。
- 网关、Feign、Kafka 和持久补偿任务共享 W3C 追踪上下文，可将链路导出到 Jaeger。见 [服务身份与链路追踪](docs/deployment.md#43-服务身份与链路追踪)。
- `mvn -B -ntp -Pintegration verify` 使用 Docker 验证下单、支付、出票、按票退票、改签、额度并发、重复核销/补票与 Redis Lua，并从 MySQL、Kafka 和 Jaeger 核对结果；前端测试与生产构建在 CI 的 `frontend` job。
- `docker/.env` 已被 `.gitignore` 忽略，**不要提交到 Git**；`docker/start-local.ps1` 不再内联任何密钥，缺失时直接报错退出
- 防复发：`tools/ci/check-secrets.ps1` 扫描全部已跟踪文件，命中已知泄露值 / `sk-` Key / 私钥块 / 配置项字面密钥即失败
- 2026-12-09：历史提交中曾出现明文密钥，已按 `.env` 轮换 `JWT_SECRET`、`INTERNAL_TOKEN`、`DATA_KEY`（未改写 git 历史）
- 生产环境请替换为密钥管理服务（Vault/KMS），并关闭 MySQL root 直连，使用最小权限账号

## 目录

```
Ticket-System
├── frontend/           Vue 3 + Vite 前端（登录/节目/选座下单/订单/票夹/核销台/票务管理/AI/原管理端/监控）
├── tools/              压测器（loadtest）、故障注入/一致性断言（chaos）、Nacos 配置发布（nacos）
├── ticket-framework/   公共组件（core/config/web/mybatis/redis/security/sharding）
├── ticket-api/         服务间 Feign 契约与传输 DTO
├── ticket-services/    12 个可独立部署的 Spring Boot 应用（Eureka、网关、10 个业务/治理服务）
├── sql/                MySQL 初始化脚本（每服务独立库）
├── docker/             Dockerfile、compose、环境变量、构建脚本、Nacos 默认配置（nacos/config）
└── docs/               架构、规格、部署、性能、故障、评测与学习指南
```
