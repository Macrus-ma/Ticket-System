# Ticket-System 从零构建学习指南

> 面向：想独立复刻、吃透或改造这个项目的人。
> **架构更新（2026-12-19）**：12 个部署单元已收敛为 8 个（order+ticket → ticket-trade-service，base-data → user，mcp → agent，customize → admin），
> 并移除了只服务内部桥接的 Kafka 与发件箱（[ADR-0003](adr/0003-service-consolidation.md)）。本指南已同步：原“异步落单/发件箱/DLT”内容
> 替换为交易核心本地事务 + 请求状态机/持久任务/对账；遇到历史设计描述时以当前代码为准。
> **通知中心更新（2026-12-19）**：部署单元随后增加为 9 个，新增 `ticket-notification-service` 与通知事件 Outbox，
> 使用 RabbitMQ 处理出票/退款/改签的用户通知（[ADR-0004](adr/0004-notification-center.md)）；
> 交易主事务仍然本地化，不恢复旧 Kafka 内部桥接。本文下方仍保留“8 单元 / 无 MQ / 无 Outbox”等表述的地方属于 ADR-0003 基线阶段，
> 与通知相关的设计、接口、故障演练以 ADR-0004、README 和 [服务实现规格](architecture/02-service-spec.md) 第 10 节为准。
> 基线：当前仓库 `HEAD b4428a3`（2026-12 中）的代码与文档。文档已按当前实现清理；代码仍在持续演进，**发现与本文不一致时以代码、测试和 SQL 为准**，并参考「§8 实现约定与踩坑清单」。
> 假设：你已会 Java 基础、SQL 基础，能看懂 Spring Boot 的 Controller/Service。若还不会，先完成 §2.1 的前置补齐，不要在项目里硬啃。
> 目标：不是"看完所有代码"，而是**能按顺序把一个可用的票务系统重新做出来，并能解释每一处失败为什么不会造成超卖、重复扣款或丢单**。

<a id="toc"></a>

**阅读地图**

- [0. 先给结论](#s0)
- [1. 项目全景：你到底在学什么](#s1)
- [2. 开始前：能力自检与最小知识集](#s2)
- [3. 学习路线与时间安排](#s3)
- [4. 分阶段详解（S0–S8）](#s4)
- [5. 从零复刻施工顺序（M0–M9）](#s5)
- [6. 源码地图：按阅读顺序查文件](#s6)
- [7. 自测题：32 问检验是否真懂](#s7)
- [8. 实现约定与踩坑清单](#s8)
- [9. 学完之后：证明、表达与进阶](#s9)
- [附录 A：常用命令](#sa)
- [附录 B：文档阅读顺序](#sb)
- [附录 C：术语表](#sc)

---

<a id="s0"></a>

## 0. 先给结论

1. **这个项目真正的难点不是"部署单元有多少个"，而是"每一步成功、下一步失败时仍然保持正确"**。学习时始终追问三个问题：
   - 这一步成功了、下一步失败了，怎么补偿？
   - 同一个操作被重复执行（重试、重放、重复点击）会怎样？
   - 某个依赖（Redis / ES / Nacos / 模型 / program 库存 / pay 渠道）挂了，系统是报错、降级还是数据错乱？
2. **推荐顺序（不要改）**：
   **跑起来 → 跟一条请求穿过网关 → 看明白一个服务的分层 → 读优化（缓存/搜索/配置）→ 交易主链路 → 并发/故障/分片验证 → AI → 前端 → 工程化**。
   先学 AI 或先做前端页面，会让你在真正值钱的交易一致性上欠债。
3. **三个必须亲手做的实验**（只读代码留不下肌肉记忆）：
   - 用两个并发请求打同一票档/同一 `clientToken`，先观察结果，再对照幂等与库存流水；
   - 停掉 Redis、重复投递支付回调做故障演练，恢复后跑一致性断言；
   - 跑一遍 RAG 评测，然后故意改坏检索，观察指标下降。
4. **时间**：按每天 4–6 小时有效学习，约 8 周；业余每天 2 小时，约 16–20 周。详细节奏见 §3.2。
5. **只学 20% 也能拿走大部分价值**：网关身份链 + 交易主链路（请求表/库存/本地事务/支付退款/对账）。其余（动态限流、MCP 细节、监控大屏、多模型、渠道签名）可以后补。
6. **文档已对齐当前实现**：早期参考实现的旧规格已从仓库移除，现有文档按当前代码重新整理。但代码、测试和 SQL 仍是最终事实来源；各文档怎么用见 §1.5 与 §8。

<a id="s1"></a>

## 1. 项目全景：你到底在学什么

### 1.1 业务闭环

一条完整的用户旅程：

```
注册/登录（手机号或邮箱，图形验证码）
  → 浏览节目、场次、票档（ES 中文检索，失败降级 MySQL）
  → 选择场次/座位（NONE / SPECIFIC / AUTO）、填写购票人
  → 提交订单：clientToken 幂等 → 票务本地准入/限购 → MySQL 远程预占库存/座位 → 本地事务落单（请求状态机处理远程失败/补偿）
  → 支付：创建支付单（P+订单号）→ Mock 渠道（默认演示）或支付宝沙箱页码支付（显式开启）→ 回调验签/查单补偿 → 通知交易核心已支付 → 同一本地事务出票 + 确认座位任务
  → 取消/超时关单：CAS 状态流转 → 回补库存 → 释放座位
  → 退款：票级部分退款（refundRequestNo，按票手续费）→ 支付侧退款 → 本地写退款台账/票状态/额度 → 释放库存；旧整单退款仅 ADMIN 用于无票订单
  → 对账：订单/库存/支付互证，只报告、不自动改数
```

运营侧另有：节目/场次/票档/座位的管理端、ES 重建、限流规则、渠道配置、服务监控。AI 侧有三个助手：**贴心助手**（Function Calling 查票/下单）、**规则助手**（RAG 规则问答）、**运维助手**（通过 MCP 查日志/指标，失败时降级本地工具）。

### 1.2 服务与端口

| 模块 | 端口 | 一句话职责 | 学习优先级 |
|---|---|---|---|
| `ticket-gateway` | 8080 | 唯一入口：路由、JWT/Cookie 会话、白名单、限流、渠道验签、traceId、服务身份签发 | P0 |
| `ticket-user-service` | 8091 | 注册、登录、验证码、登录会话、购票人、证件号加密；地区、渠道（原 base-data 并入） | P0 |
| `ticket-program-service` | 8083 | 节目/分组/场次/票档/座位/库存/搜索/缓存 | P0 |
| `ticket-trade-service` | 8084 | 交易核心：下单准入/限购风控、订单、超时、库存任务、出票、退改签、核销、对账（原 order+ticket 合并） | P0 |
| `ticket-pay-service` | 8085 | 支付单、渠道、回调、退款、支付→订单通知 | P0 |
| `ticket-agent-service` | 8086 | AI 三助手、工具调用、RAG、内置 MCP 工具服务（`/mcp`）、评测、会话/调用链（原 mcp 并入） | P1 |
| `ticket-admin-service` | 10082 | 监控中心（Eureka 发现 + actuator 聚合 + 告警）+ 限流规则管理（原 customize 并入） | P2 |
| `ticket-eureka-server` | 8761 | 注册中心 | P1 |
| `frontend` | 5173 | Vue 3 + Vite 前端 | P1 |

外部依赖：MySQL 8.4、Redis 7.4、RabbitMQ 4（仅通知中心）、Elasticsearch 9.4.9、Nacos 2.5.2（配置中心）、Eureka（服务发现）、Jaeger（可选）。旧 Kafka 已移除。
Docker 方式下宿主机默认端口分别是 MySQL **13306**、Redis **26379**、ES 9200（容器内 3306/6379/9200），避免与本机已有服务冲突。

> P0 = 不学就无法理解项目；P1 = 构成完整能力闭环，交易学完后学；P2 = 第一轮可略读，第二轮再补。

### 1.3 技术栈：每样东西在项目里解决什么

| 层 | 技术 | 在本项目的用途 |
|---|---|---|
| 语言/框架 | JDK 21、Spring Boot 4.2.0 | record、switch 表达式、虚拟线程生态；所有服务的基座 |
| 微服务 | Spring Cloud 2026.0.0（Gateway、OpenFeign、LoadBalancer、Eureka） | 网关、服务间调用、注册发现（9 个部署单元，含通知中心） |
| 数据层 | MyBatis-Plus 3.5.19、MySQL 8.4 | 分页、审计、乐观锁、逻辑删除；每部署单元独立库（交易核心订单分片表 + 票务单表共用数据源） |
| 缓存/协调 | Redis 7.4、Caffeine | 详情 L1/L2 缓存、会话、限流、分布式锁、座位视图、延迟队列 |
| 异步/任务 | 持久任务表 + 定时重试 + 通知 RabbitMQ/Outbox（无 Kafka） | 库存确认/释放、支付通知、退款/改签重试、对账；下单/出票已本地事务化；通知 Outbox 只服务用户通知 |
| 搜索 | Elasticsearch 9.4.9 | 节目中文检索，异常回落 MySQL |
| 分库分表 | ShardingSphere-JDBC 5.5.3 | 订单 2 库×4 表、支付 2 库×2 表；票务单表以 `!SINGLE` 并入交易数据源；分片基因在订单号末尾 |
| 配置/发现/治理 | Nacos 2.5.2（配置，自研 ConfigData 客户端）+ Eureka（发现） | 配置中心、热更新、不可用时降级本地 yml；服务注册发现 |
| AI | Spring AI 2.1.0（ChatClient、Tool Calling、VectorStore、MCP） | 助手、RAG、MCP、模型熔断 |
| 前端 | Vue 3.5 + vue-router 4 + Vite 7 | 列表、选座下单、订单、AI SSE、管理/监控 |
| 验证 | JUnit 5、Testcontainers、零依赖压测器、PowerShell 演练脚本 | 单元/集成/并发/容量/故障/评测 |

### 1.4 项目价值分层：哪些是"骨头"，哪些是"装饰"

**P0：必须能讲清楚、能自己写出来**

1. 下单幂等：`clientToken` 唯一请求表 + 参数指纹 + 粘性失败结果。
2. 库存/座位：MySQL 事务内的条件更新、预占行锁、座位锁定、库存流水唯一约束、释放幂等、迟到扣减防护。
3. 一致性边界：下单准入/订单/出票/退款台账在同一本地事务；跨服务只剩 program 库存与 pay 支付渠道，用请求状态机 + 持久任务 + 重试 + 对账收敛。
4. 超时关单：数据库到期扫描 + Redis 延迟队列，CAS 取消，持久化库存任务。
5. 支付/退款：确定性单号幂等、回调幂等、支付→订单通知重试、关单与支付竞争的自动退款、退款先查后退。
6. 对账：三类数据（库存/订单/支付）对账、6 类 finding、UNKNOWN 降级、只报告不修数、反向丢单兜底。
7. 分片：分片基因、路由算法、查询命中/广播、唯一索引为什么仍成立、无分布式事务的边界。
8. 缓存三防与多级缓存一致性；网关身份链路（用户 JWT + Redis 会话 + 网关短期令牌 + 服务间令牌）。
9. 降级：ES、Nacos、AI Key、MCP、Redis、program/pay 依赖各自"坏了会怎样"。

**P1：项目之所以完整、可信**

- 读优化（Caffeine + Redis + Pub/Sub）、ES 搜索、Nacos 配置中心、滑动窗口限流、动态规则。
- 集成测试、压测、故障注入、一致性断言、RAG 离线评测、CI。
- AI 工具调用与 RAG、MCP 运维助手、会话/trace 可观测。
- 前端主流程与 SSE。

**P2：第一轮先略读，别一开始陷进去**

- 渠道签名与开放 API（当前仓库有过滤器，但未发现对应的 `/api/open/**` 路由/控制器，先核对再投入）。
- 动态限流规则的运营流程、监控中心告警状态机、MCP 全量工具、多模型切换/熔断/Guardrail、PII、渠道密钥体系。

### 1.5 文档怎么用：设计说明，而不是唯一事实来源

仓库文档已按当前代码清理；使用时分清"设计说明"和"最终事实"：

| 资料 | 它是什么 | 怎么用 |
|---|---|---|
| `README.md` | 当前能力与快速开始 | 第一份读，作为入口 |
| `docs/architecture/01-architecture-design.md` | 总体设计：模块、分层、鉴权、下单/库存/支付/分片/缓存 | 主参考；读完能建立全局图 |
| `docs/architecture/02-service-spec.md` | 服务契约与接口、行为规范 | 写代码/查接口时按服务查阅 |
| `docs/architecture/03-seat-selection.md` | 当前库存/座位权威与事务 | 库存问题以它和代码为准 |
| `docs/architecture/04-elasticsearch-search.md` | ES 设计 | 读缓存/搜索阶段用 |
| `docs/adr/0001`、`0002` | 版本矩阵、Nacos 客户端决策 | 解释"为什么是这套版本/为什么不用 starter" |
| `docs/performance.md`、`chaos.md`、`ai-eval.md` | 压测方法、故障演练、评测证据 | 第二、三阶段当验收标准；注意各节日期，历史测量用于学习口径与复现方法 |
| `docs/local-start.md`、`deployment.md`、`api-docs.md` | 启动、部署、接口文档 | 动手时查阅 |
| `frontend/README.md`、`tools/README.md` | 前端约定、工具脚本说明 | 做前端/验证时查阅 |
| `docs/learning-guide.md` | 本指南 | 规划学习路线与自测 |

一句话：**先跑代码和看测试，再把文档当设计说明；两者冲突时以代码、SQL、测试和实际响应为准。** 文档已清理为当前实现，但仍会随着代码演进；发现新的不一致，优先修文档，不要沿用旧结论。

### 1.6 学完你能做到什么

- 能在白纸上画出：登录鉴权链路、下单预占→落单→超时→支付→退款链路、缓存失效链路、RAG 检索链路。
- 能从零实现一个单库同步版票务系统，再按步骤加上缓存、ES、分片、限流；理解“哪些动作放本地事务、哪些跨服务靠补偿”。
- 能解释每一张"补偿表/任务表"存在的原因，能判断一项新需求应该改哪一层。
- 能写并发测试、跑压测与故障演练、用一致性断言和 RAG 评测证明系统没有退化。
- 能判断文档和代码哪个更新、一个设计为什么不是另一种写法。

<a id="s2"></a>

## 2. 开始前：能力自检与最小知识集

### 2.1 自检清单

满足 7 项以上可以直接从 S0 开始；不足 4 项，先用 1–2 周补基础，不要在项目里边学边卡：

- [ ] Java 21：record、switch 表达式、文本块、lambda/Stream、`CompletableFuture` 或线程池的基本用法。
- [ ] Spring Boot：Bean 注入、配置绑定、Profile、`@Valid`、全局异常、Filter/Interceptor、`@Scheduled`、`@Transactional`。
- [ ] Maven：多模块坐标、父 POM、依赖管理、`-pl`/`-am`、`spring-boot:run`。
- [ ] MySQL：索引、事务与隔离级别、行锁、`UPDATE ... WHERE` 条件更新、`EXPLAIN`、表设计。
- [ ] Redis：String/Hash/ZSet、TTL、Pub/Sub、Lua 脚本、`SETNX`。
- [ ] HTTP/JSON：REST、状态码、Header/Cookie、JWT、SSE。
- [ ] 测试：JUnit 5、Mockito、`@SpringBootTest` 或 Testcontainers 的基本认识。
- [ ] Vue 3：组件、组合式 API、路由、`fetch`、Promise。
- [ ] Docker：compose 启停、看日志、进容器；Git 与 PowerShell 基础。

**不用提前学**：Redis Lua 底层、ES 集群、ShardingSphere 源码、Spring AI 全部 API、Vue 工程化全家桶。这些在实践中遇到再学。

### 2.2 最小知识集：学到这里就够

| 主题 | 够用标准 | 项目落点 |
|---|---|---|
| Java + Spring Boot | 能写 REST + 校验 + 异常 + 事务 + 单元测试；能解释 Bean 生命周期大致顺序 | 所有服务 |
| Spring Cloud | 知道 Eureka/Feign/Gateway 的职责与请求走向，不必读源码 | 网关、`ticket-api` Feign 契约 |
| MySQL | 能写条件更新、行锁事务，能解释"为什么这样防超卖" | 库存、订单、支付 |
| Redis | 会写简单 Lua、懂 TTL/缓存/会话/限流键设计 | 缓存、会话、限流、延迟队列 |
| 分布式一致性 | 懂本地事务边界、幂等、重试/补偿、持久任务与对账；知道 Outbox/Kafka 的设计思想（交易旧 Kafka/Outbox 已移除，通知中心保留独立 Outbox/RabbitMQ） | 交易核心本地事务、program/pay 远程边界、请求状态机与对账 |
| ShardingSphere-JDBC | 懂分片键、路由、绑定表、广播；不要求读引擎源码 | 订单/支付分片 |
| Spring AI | 懂 ChatClient、`@Tool`、Tool Calling、VectorStore、Advisor 概念 | AI 助手 |
| Vue 3 | 能改页面、看懂路由/请求封装/SSE 解析 | 前端 |
| Docker + Maven | 能一键起、能定位编译/依赖问题 | 启动、CI、集成测试 |

### 2.3 环境与启动准备

- 硬件：建议内存 ≥ 8GB。本地启动是 9 个独立 JVM 进程（Eureka + gateway/user/program/trade/notification/pay/agent/admin），每个约 300–500MB。
- 最低依赖：JDK 21、Maven 3.9+、MySQL 8.4、Redis 7.4；Docker Desktop 可选；前端需要 Node 20+。
- 可选项：Elasticsearch、Nacos 不装也能起，分别降级为 MySQL 搜索、本地 yml；Kafka 已从架构移除。
- 首次：`copy docker\.env.example docker\.env`，填写 `MYSQL_PASSWORD`、`JWT_SECRET`（≥32 字符）、`DATA_KEY`（Base64 解码后 32 字节）、`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY`（后两者 ≥32 字符）；`docker\.env` 已被忽略，**不要提交**。
- 启动：本机依赖已有 MySQL/Redis 时用 `.\docker\start-local.ps1`；全部交给 Docker 时用 `.\docker\build-and-run.ps1`。前端 `cd frontend; npm install; npm run dev`。
- 细节、排错与关闭方法都在 [`docs/local-start.md`](local-start.md)，遇到问题先看那里。

### 2.4 学习方法：六个动作

1. **先跑再看**：任何模块，先在系统里把它跑一遍（点页面或调 Swagger），再读代码。没有行为预期，代码只会变成符号。
2. **垂直切片**：一次只跟一条请求走到底：Controller → 应用服务 → 领域 → 仓储/缓存 → 返回。不要按文件夹字母顺序读完所有文件。
3. **先预测再验证**：读之前写下"我猜这里会发生什么"，然后用日志、数据库、Redis、响应验证。猜错的地方才是知识盲区。
4. **复现式学习**：先写"坏版本"（如 `读库存 → 判断 → 写回`），用并发压出超卖，再对照项目方案修好。理解问题比背方案牢。
5. **输出倒逼**：每个阶段结束，画一张时序图/状态图，并用 3 分钟讲给一个假想听众；讲不顺的地方回去读。
6. **始终问"另一种方案为什么不选"**：为什么库存权威在 MySQL 而不是 Redis？为什么订单用分片基因而不是全局索引？为什么不用 XA？为什么 ES 只做读？这些答案才是面试和设计能力。

### 2.5 第一轮先别做这些

- 别一开始就把全部文档（尤其 `docs/architecture/02` 这类长规格）从头背到尾；先跑通，按阶段只读当前需要的章节。
- 别在第一次就跑通之前就打开 ES / 分库分表 / Nacos；先让单库同步链路成立，再逐项打开。
- 别一开始读渠道签名、MCP 运维、监控中心、多模型/熔断；它们是第二轮的甜点。
- 别只收藏不运行；别抄代码不看失败路径；别用"端口能通"当验收。

<a id="s3"></a>

## 3. 学习路线与时间安排

### 3.1 阶段总表

| 阶段 | 主题 | 核心问题 | 预计 |
|---|---|---|---|
| S0 | 跑起来 | 系统长什么样、怎么用、怎么定位问题？ | 1–2 天 |
| S1 | 一条请求的旅程 | 请求如何安全到达服务、如何被追踪、如何统一返回？ | 3–4 天 |
| S2 | 一个服务的分层 | 业务代码怎么组织，为什么 Controller 不能碰 Mapper？ | 4–5 天 |
| S3 | 读多写少 | 缓存/搜索/配置如何既快又能在故障时降级？ | 4–5 天 |
| S4 | 交易主链路 | 一笔订单如何不重、不超卖、不丢单、可退款？ | 8–12 天 |
| S5 | 并发、分片与可靠性验证 | 规模上来了、依赖挂了，怎么证明仍然正确？ | 5–7 天 |
| S6 | AI Agent | 如何把 LLM 接入业务工具，并做到可降级、可评测？ | 7–10 天 |
| S7 | 前端 | 用户如何完成登录/选座/下单/支付/看 AI？ | 4–6 天 |
| S8 | 工程化与可观测 | 怎么让整套东西可重复构建、可压测、可演练？ | 3–5 天 |

> 时间按"有效学习"估计；S4 是重点，建议给它至少两周里的主要精力。S5 和 S8 有重叠，可穿插进行。

### 3.2 紧凑版 8 周日程

| 周 | 阶段 | 重点 | 本周必须留下的产出 |
|---|---|---|---|
| 1 | S0 + S1 | 启动、冒烟、网关/鉴权/traceId | 登录与鉴权请求时序图；能复现 401/429 |
| 2 | S2 | 四层结构、MyBatis-Plus、用户/节目 | 新增一个小接口 + 单元测试；能讲清各层职责 |
| 3 | S3 | 缓存三防、L1/L2、ES 降级、Nacos | 一页缓存/降级机制笔记；完成 ES 关闭演练 |
| 4 | S4.1–S4.2 | 表结构、状态机、幂等请求、库存/座位 | 单库下单成功；同 token 并发只生成一单 |
| 5 | S4.3–S4.5 | 请求状态机/库存任务/超时补偿、支付、退款、通知、对账 | 取消/支付/退款闭环；能解释请求状态、持久任务与本地事务边界 |
| 6 | S5 | 分片路由、集成测试、压测、故障演练 | 跑通 `ConcurrencyIT`/`CommerceIT`；压测 + 断言 |
| 7 | S6 | 工具调用、RAG、MCP、评测 | 无 Key 降级、RAG 基线、停 MCP 降级 |
| 8 | S7 + S8 | 前端主流程、CI、复盘 | 前端可用；`mvn test`/CI 检查通过；3 分钟讲解 |

业余节奏：把上表每周拆成两周，顺序不变，约 16–20 周。若某周只能完成一半，优先保证 **S4 的交易闭环**，不要用前端页面"补齐进度"。

### 3.3 时间不够时的裁剪顺序

**必须保留**：S0 → S1 → S2 → S4（至少同步单库版 + 幂等/支付/退款/超时）→ S5（至少并发/一致性）→ S6 的「工具调用 + RAG 概念 + 无 Key 降级」。

**可以压缩**：S3 的 ES 细节、S5 的容量压测、S6 的 MCP/多模型/Guardrail/评测、S7 整块（如果只做后端）、S8 的大部分。

**可以暂缓**：渠道签名/开放 API、动态限流规则、监控中心前端、MCP 全部工具、AI 高级防护。不要因为"想全"而卡在 P2。

---

<a id="s4"></a>

## 4. 分阶段详解（S0–S8）

**路径约定**（为了不把每一行都写成超长路径）：除特别说明外，
- `order/application/Foo.java` 表示 `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/Foo.java`；
- `program/application/Foo.java` 同理表示 `ticket-services/ticket-program-service/src/main/java/com/ticket/program/application/Foo.java`；
- `common-core/...` 表示 `ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/...`；`common-web`、`common-redis`、`common-security`、`common-config`、`common-sharding` 同理；
- `ticket-api/...` 是服务间契约；`frontend/src/...` 是前端；`tools/...`、`sql/...`、`docs/...` 是仓库根下对应目录。

### S0 跑起来：先让系统在你眼前工作（1–2 天）

**目标**：把 9 个后端进程、前端和中间件跑起来，完成一次"登录 → 浏览 → 下单 → Mock 支付 → 出票/票夹 → 按票退票或改签 → 核销"的体验，并能找到每个服务的日志。

**先修**：§2.3 的环境；PowerShell 基本命令；会用 Swagger 或浏览器 DevTools。

**学什么**

1. 两种启动方式：`.\docker\start-local.ps1`（本机 MySQL/Redis，增量 `mvn install` 后逐个启动）与 `.\docker\build-and-run.ps1`（Docker 全量编排）的差别与适用场景。
2. 哪些组件可以缺席：ES 不开 → MySQL 搜索；Nacos 不在 → 本地 yml；Kafka 已从架构移除。先学会在“降级形态”下启动，可以少一半环境问题。
3. 端口、日志、健康检查：`logs\<service>.log`、`/actuator/health`、Eureka 控制台、统一 Swagger。
4. 种子账号：`sql/01_ticket_user.sql` 里 `13800000000 / Admin@123456`（管理员）、`13900000000 / 123456`（普通用户）。首次注册需要图形验证码；先用种子账号直接登录更省事。
5. 前端通过 Vite 的 `/api` 代理访问网关；后端必须先起。

**按顺序读**

- `README.md` 的「架构概览」「架构」「快速开始」「功能」「目录」；
- `docs/local-start.md` 的 §0–§4、§6、§7；
- `docs/deployment.md` 的 §3、§6（冒烟命令）；
- `frontend/README.md`（页面与关键约定）；
- `sql/01_ticket_user.sql` 尾部种子账号。

**动手 / 验收**

- 看到启动脚本打印 8 行 `UP`（eureka、gateway、user、program、trade、pay、agent、admin）；能说出每个端口对应哪个服务。
- 打开 `http://localhost:8080/swagger-ui.html`、`http://localhost:8761`、`http://localhost:5173`。
- 用种子账号在前端完成：浏览 → 选场次/票档/座位 → 添加购票人 → 下单 → Mock 支付 → 查看订单 → 取消一个待支付订单。
- 打开 `logs\trade-service.log` 找到刚才那次请求的日志；在数据库里找到对应 `d_order_request`、`d_order`、`d_stock_log` 行。
- 说清两种启动方式各自适合什么时候，哪些组件不开会怎样降级。

**注意**

- Docker 方式下 MySQL/Redis 的宿主机端口默认是 13306/26379，不是常见的 3306/6379；本机连库时不要连错。
- `docker/.env` 里有密码和密钥，已被 `.gitignore` 忽略；任何情况下不要提交或用它举例。
- 本地启动脚本会先执行 `mvn -B -DskipTests install`；只重启服务且确认框架/API 模块没变时可用 `-SkipBuild`。
- 初次启动较慢（每个服务独立 JVM 与健康检查），先看日志里的第一条 `[ERROR]`，不要从头猜。

---

### S1 一条请求的旅程：网关、鉴权、身份与追踪（3–4 天）

**目标**：能独立画出"登录"和"登录后访问受保护接口"的时序图，指出每一步由谁校验、失败会返回什么，能定位 401/403/429/503。

**先修**：HTTP/JSON/Cookie/JWT、Spring Filter 与拦截器。

**学什么**

1. **路由**：网关是 WebFlux 应用，按 `/api/**` 路由到 `lb://ticket-xxx-service`，并做 `StripPrefix`。服务本身没有额外 context-path，所以 Swagger 里看到的 controller 路径与经网关的路径差一个前缀。
2. **用户鉴权**：前端用 `POST /api/user/auth/browser-login` 登录，服务端把 JWT 写入 **HttpOnly Cookie**（`path=/api`、`SameSite=Lax`）；网关同时接受 Bearer token 与 `token` 头（供 Swagger/脚本调试）。网关过滤器按显式白名单放行公开接口，其余默认要求登录。
3. **会话可撤销**：JWT 验签通过还不够。网关还要用 Lua 检查 Redis 里的登录会话代号（generation）与 `jti`（sessionId），所以登出、改密、禁用可以让已签发 token 立即失效。
4. **身份不可伪造**：网关先剥离外部传入的 `X-User-Id`、`X-User-Role`、服务令牌等头，再由自己的 RSA 私钥签发短期 `X-Ticket-Gateway-Token`（绑定目标服务、方法、路径、用户，约 15 秒）。下游 `TicketRequestContextFilter` 验签后写入 `UserContext`。**下游不直接信任任何用户头**。
5. **服务间鉴权**：Feign 调用 `/internal/**` 时，`FeignServiceIdentityInterceptor` 自动附加 `X-Service-Token`（60 秒、按目标 audience 校验）；`ServiceIdentityFilter` 在服务端把关。网关令牌与内部令牌是两套东西。
6. **统一返回与异常**：`Result{code,message,data,traceId}`；`BusinessException` + `ResultCode`；`GlobalExceptionHandler` 把校验失败、未授权、业务异常等统一翻译；`ResultTraceAdvice` 补 traceId。
7. **追踪**：`TraceIdGlobalFilter` 生成/透传 traceId，下游通过请求上下文和 MDC 记录到日志；异步任务/Feign 也会透传（后续在 S4/S8 会再见到 `TaskTracing`）。
8. **限流（先知道）**：网关 `RateLimitGlobalFilter` 用 Redis ZSET + Lua 做滑动窗口，超限返回 429 + `Retry-After`；Redis 异常默认 fail-open。动态规则与热加载放到第二轮再深究。
9. **过滤器顺序**：TraceId（最高）→ 渠道验签（+5）→ JWT（+10）→ 限流（+20）→ 路由后的服务身份签发（`RouteToRequestUrlFilter` 之后）。读网关时按这个顺序把请求串起来。

**按顺序读**

1. ★ `common-core/api/Result.java`、`ResultCode.java`、`exception/BusinessException.java`、`context/UserContext.java`；
2. ★ `common-web/handler/GlobalExceptionHandler.java`、`advice/ResultTraceAdvice.java`、`filter/TicketRequestContextFilter.java`；
3. ★ `common-security/jwt/JwtTokenProvider.java`、`jwt/LoginSessions.java`；`common-web/filter/ServiceIdentityFilter.java`、`interceptor/FeignServiceIdentityInterceptor.java`；
4. ★ `gateway/filter/JwtAuthGlobalFilter.java`、`gateway/filter/TraceIdGlobalFilter.java`、`gateway/filter/GatewayServiceIdentityFilter.java`、`gateway/application.yml` 的 routes；
5. `common-security/identity/ServiceIdentity.java`（能看懂 gatewayToken/verifyGateway/tokenFor/verifyCaller 即可）；
6. `user/interfaces/rest/UserAuthController.java`、`user/application/UserAuthServiceImpl.java`（登录部分）、`user/infrastructure/cache/RedisLoginSessionRepository.java`；
7. 任选一个 `ticket-api` 里的 Feign client（如 `ticket-api/ticket-user-api`）看契约如何声明。

**动手 / 验收**

- 不登录调用 `GET /api/order/orders` → 401；公开的 `GET /api/program/programs` → 200。
- 用前端登录后在 Network 面板确认 Cookie；清掉 Cookie 再访问 → 401。用 Swagger 调 `login` 并把 token 填入 Authorize 也走通登录与受保护接口。`logout` 后原会话立即失效。
- 连续输错密码 5 次，观察锁定；访问 `/api/admin/monitor/...` 用普通用户 → 403。
- 在网关与服务日志里用同一个 `traceId` 找完整链路；响应体里也能看到 traceId。
- 画出三张图：浏览器登录；带 Cookie 的业务请求；Feign 内部调用（都要标出 Cookie/JWT/网关令牌/服务令牌的位置）。
- 验收问题：为什么不直接信任 `X-User-Id`？为什么既要有用户 JWT 又要有网关/服务令牌？白名单为什么必须显式枚举？会话代号解决什么问题？

**注意**

- 网关身份头是 `X-Ticket-Gateway-Token`（下游验签后恢复 `UserContext`）；会话 Redis key 以 `LoginSessions` 为准。不要按"直接注入用户头"的简化模型理解网关。
- 前端用 Cookie，Swagger 的 Authorize 用 token；两者都走 `JwtAuthGlobalFilter`，不要混为一谈。
- `/internal/**` 与 `/channel/internal/**` 是内部接口，直连服务调试时要带服务令牌；正常业务经网关访问，不需要自己造令牌。
- 网关是 WebFlux/Reactor 代码，看到 `Mono`/`flatMap` 不要慌：先看"过滤顺序 + 放行/拒绝分支"即可。

---

### S2 一个服务的分层：以用户和节目服务为例（4–5 天）

**目标**：能独立跟踪一个业务请求从 Controller 到数据库再返回；理解分层与依赖方向；能安全地加一个小功能并补测试。

**先修**：Spring Boot、MyBatis-Plus 基本使用、SQL 与表设计。

**学什么**

1. **模块地图**：根 `pom.xml` 管版本与模块；`ticket-framework/*` 是可复用的公共组件；`ticket-api/*` 是 Feign 契约与 DTO；`ticket-services/*` 是可部署应用。
2. **分层的真实落点**：`interfaces → application → domain ← infrastructure`。用例接口与用例实现统一放在 `application`（如 `ProgramQueryServiceImpl`、`OrderServiceImpl`），命令、转换器、事件、定时任务也在 `application`；Controller 依赖应用接口，不碰 Mapper，domain 不依赖 Spring/MyBatis，`@Transactional` 只在 application 层。
3. **对象转换**：请求 DTO/Command → domain 模型 → PO → 响应 DTO/Assembler；PO 与领域模型分离；MapStruct/手写转换器。重点看 `ProgramWriteConverter`、`ProgramReadConverter`、`ProgramAssembler`。
4. **入参校验与错误**：`@Valid` 只校验字段级规则；跨字段/业务不变式在应用层集中校验（如购票人数量必须等于票数、不能重复）。错误统一抛 `BusinessException`，不要返回 null 当错误。
5. **MyBatis-Plus 公共层**：`BasePO`、审计字段自动填充、逻辑删除、乐观锁、分页插件（限制单页上限、BlockAttack 防全表更新/删除）；看 `common-mybatis`。
6. **ID 与时间**：应用层雪花 ID（19 位）；`SnowflakeIdGenerator`；订单号在雪花号末尾编码 `userId % 10000`，为后续分片埋基因。金额用 `BigDecimal`，时间用 `LocalDateTime`。
7. **用户服务**：注册（手机号/邮箱、图形验证码、密码强度、BCrypt）、登录失败锁定、会话、购票人；证件号使用 AES-GCM 加密（`AesGcmCipher`/`DataSecurityConfig`）。注意这些加密与密钥属于安全边界，读代码时不要复制密钥。
8. **节目服务**：节目 → 分组/场次 → 票档 → 座位；`d_program_show_time`、`d_ticket_category`、`d_seat` 的关系；管理端写接口、公共只读接口、内部接口的区别；座位布局初始化在 `SeatLayoutInitializer`。

**按顺序读**

1. `sql/01_ticket_user.sql`、`sql/02_ticket_program.sql`（先看表注释与唯一键）；
2. ★ `program/interfaces/rest/ProgramController.java` → `program/application/ProgramQueryServiceImpl.java` → `program/domain/model/Program.java`、`TicketCategory.java` → `program/infrastructure/persistence/ProgramRepositoryImpl.java` → `ProgramConverter`；再走一遍管理端写入 `ProgramAdminServiceImpl`；
3. ★ `user/application/UserAuthServiceImpl.java`（注册/登录/失败锁定/会话）、`user/interfaces/rest/UserAuthController.java`、`user/infrastructure/security/AesGcmCipher.java`、`user/infrastructure/cache/*`；
4. ★ `common-mybatis/.../MybatisPlusConfig.java`、`AuditMetaObjectHandler.java`、`.../BasePO.java`；
5. `common-core/util/SnowflakeIdGenerator.java`；`program/application/SeatLayoutInitializer.java`；`program/application/ProgramShowTimeServiceImpl.java`；
6. `ticket-api/ticket-program-api` 与 `ticket-api/ticket-user-api` 的 DTO，理解跨服务契约的边界。

**动手 / 验收**

- 用一句话说出 Controller、应用服务、领域、基础设施各负责什么，以及"为什么 Controller 不应该注入 Mapper"。
- 选一个已有字段（例如节目列表的某个查询条件），沿 `Controller → 服务 → Mapper → SQL/PO → DTO` 完整走一遍；**不要跳过 PO/转换器**。
- 给节目服务加一个很小的只读功能（比如按标题片段过滤，或新增一个只读字段）并补一个单元测试；通过 Swagger 验证。
- 故意传非法参数（数量为 0、购票人数量与票数不一致），确认返回的错误码/提示统一且可读。
- 在代码里找到：哪里开启事务、哪里做业务不变式校验、哪里生成 ID、哪里做逻辑删除、哪里做审计字段填充。

**注意**

- 用例接口与用例实现均在 `application` 层；Controller、应用服务、领域、基础设施的依赖方向以代码为准，读代码时先找 Controller，再顺调用链。
- 项目文档 `architecture/02` 的分层描述与当前代码一致；修改分层时先确认依赖方向与事务边界。
- 用户名/邮箱唯一性、分片键更新限制、加解密密钥格式这些"边界"比 CRUD 本身更值得关注。

---

### S3 读多写少：缓存、搜索与配置（4–5 天）

**目标**：理解节目详情/票档的读路径如何同时做到"快、抗穿透、少击穿、防雪崩"，以及 ES/Nacos 不可用时如何降级。

**先修**：S2；Redis 基本数据结构；ES 的倒排索引与分词概念。

**学什么**

1. **多级缓存**：节目详情/票档 = Caffeine L1（本机 1 分钟）+ Redis L2（详情约 30 分钟 + 0–300 秒随机抖动，票档约 10 分钟）。L1 是为了减少 Redis 往返，L2 跨实例共享。
2. **缓存三防**：
   - 穿透：布隆过滤器（启动预热、新增时写入）+ 空值缓存（60 秒）；随机/不存在 ID 不应反复打库。布隆异常时 fail-open。
   - 击穿：`LocalKeyLocks` 本地 `ReentrantLock` 单飞，二次检查后再回源；只保证 JVM 内单飞，跨实例仍可能回源多次。
   - 雪崩：详情 TTL 随机抖动；L1/L2 分层降低 Redis 压力。
3. **一致性**：Cache-Aside，写库后删缓存；管理端修改节目/上下架时删除 L1+L2，并通过 Redis Pub/Sub（`ticket:cache:evict`）通知所有实例清本机 L1。注意：**删除在数据库事务提交前发生**，存在短时脏缓存窗口，由 TTL 兜底；这是可讨论的取舍，不是"绝对强一致"。
4. **库存/座位的权威在哪里**：**MySQL 事务内条件更新 + 预占行锁 + 库存流水**（S4 的 `StockDbService`）；Redis 只承担座位图/余票视图缓存、延迟队列、锁、会话、限流。座位视图由持久化缓存任务按版本刷新，过期或 Redis 不可用时读取数据库。详见 `docs/architecture/01` 与 `03-seat-selection.md`。
5. **ES 搜索**：`title^4, subtitle^2, venueName^2, cityName, description` 的 `multi_match` + 城市/分类/状态过滤 + 时间/价格排序；`cjk` 分词；启动建索引，`reindex-on-startup` 默认开启；写操作后同步单条，失败只记日志；`/admin/es/reindex`、`/admin/es/status`；ES 未启用/异常时 `ProgramSearchServiceImpl` 返回空，由查询服务回落 MySQL LIKE。
6. **Nacos 配置中心**：自研 `ticket-common-config` 接入 Boot 4.2 的 ConfigData 扩展点；`optional:nacos:ticket-common.yml` + `<服务名>.yml`；启动拉取 + 运行期监听，支持 `@ConfigurationProperties` 重绑与 `@RefreshScope`。Nacos 不可用时用本地 yml；**若启动时就不可用，不会注册监听，恢复后需重启**。密钥类配置仍走环境变量。
7. **分布式锁**：`RedisLock` = `SET NX PX` + 随机 token + Lua 校验释放 + 定时续期；`@DistributedLock` 用于节目编辑/上下架等"同一节目串行"的场景，**不用于订单幂等**（订单靠数据库唯一键/请求表）。对账、告警投递等定时任务用锁保证单实例执行。
8. **限流与规则（顺带了解）**：静态规则在网关 yml，动态规则由 customize 服务写 Redis Hash + 版本号，网关每 5 秒轮询版本；动态规则为空会回退 yml。第一轮知道链路即可，细节留待第二轮。

**按顺序读**

- ★ `program/application/ProgramQueryServiceImpl.java`（详情读取管线：校验→布隆→空值→L1→L2→单飞回源）；
- ★ `program/infrastructure/cache/ProgramCacheRepositoryImpl.java`、`ProgramBloomFilter.java`、`BloomFilterHasher.java`、`LocalKeyLocks.java`、`CacheEvictionListener.java`；
- ★ `program/application/ProgramAdminServiceImpl.java`（写库与失效、`@DistributedLock`）；
- ★ `program/application/ProgramSearchServiceImpl.java`、`program/infrastructure/search/ElasticsearchProgramSearchRepository.java`；
- ★ `docs/architecture/04-elasticsearch-search.md`、`docs/adr/0002-nacos-config-center.md`；
- `common-config` 下的 `NacosConfigDataLocationResolver`、`NacosConfigDataLoader`、`NacosConfigRefresher`（先看类注释与主流程）；
- `common-redis/lock/RedisLock.java`、`DistributedLockAspect.java`、`LocalLockRegistry.java`；
- `program/application/SeatServiceImpl.java`、`StockCacheRepositoryImpl.java` 与 `program/infrastructure/persistence/mapper/StockCacheTaskMapper.java`（看"视图异步刷新、DB 才是权威"）。

**动手 / 验收**

- 反复请求不存在的节目 ID（例如随机大数），观察数据库日志/缓存日志：不应每次回源；构造布隆放行的不存在 ID，验证空值缓存。
- 查 Redis 里的节目详情/票档键与 TTL；手动删除后请求，观察回源与 TTL 变化。
- 停掉 ES（或在同终端设置 `PROGRAM_ES_ENABLED=false` 后重启节目服务），确认列表仍可用（退化到 MySQL），再恢复。
- 如果你有 Nacos：改一个可热更新参数（如监控检查周期），观察日志热更新；再停 Nacos 重启服务，确认本地 yml 仍可用。
- 验收问题：三种缓存问题各由什么解决？L1 失效为什么需要广播？为什么库存权威不能是 Redis？ES 写索引失败后不一致如何修复？Nacos 启动时不可用与运行期不可用有什么区别？
- 可选：在本地起第二个节目服务实例（改端口）验证跨实例 L1 失效广播；时间不够可只读代码。

**注意**

- 单飞只在本机内；缓存失效先于事务提交、跨实例广播失败、L1 的短时脏读都是"设计已知的窗口"，要能说出兜底手段（TTL、二次检查、重建索引、重试），不要把它们说成"完全解决"。
- 布隆过滤器不能删除元素；删除节目后的存在性判断依赖空值缓存与 TTL，不要假设布隆会立刻更新。
- 当前 `StockDbService` 是库存权威；不要把 `lua/stock_deduct.lua` 等脚本误当成扣库存的唯一路径（它们现在主要服务于视图/缓存与对账辅助）。
- 先读 `docs/architecture/04` 与 ADR-0002，再读 `common-config` 源码；否则容易被 Boot 4.2 ConfigData 的扩展点绕晕。

---

### S4 交易主链路：一笔订单如何安全成交（8–12 天）

**这是全项目最重要、最值得慢下来的阶段。** 如果时间只允许学一个阶段，就学这里。当前架构下订单与票务已合并为 `ticket-trade-service`，Kafka/发件箱已移除（ADR-0003）；理解重点从“消息怎么投递”转为“本地事务边界放在哪、跨服务（program 库存、pay 支付）失败怎么补偿”。

**先记住这条主链（后面所有细节都挂在这条链上）**

```
1. 幂等：d_order_request 唯一 (user_id, client_token)，参数指纹，粘性失败结果
2. 本地准入：票务模块 PurchaseAdmissionService 做风控评估、验证码校验、实名限购额度预占
3. 认领：REQUESTED + 租约；截止时间（默认 5 分钟）内允许重试
4. 预占：校验购票人归属（远程 user）→ 远程 program 扣库存/锁座 → 得到价格、座位、总额
5. 落单：本地事务把请求 REQUESTED→CREATED + 写订单/明细/购票人（票务单表同库，可同事务）
6. 读己之写：落库即返回；并发/未提交时返回 pending=true，客户端轮询状态
7. 超时：每 10 秒合并「数据库到期扫描 + Redis ZSet」；CAS 取消 + 持久化 RELEASE 库存任务
8. 支付：P+订单号 幂等支付单 → 回调验金额/幂等 → 支付单 CAS → 通知表重试 → 交易核心 markPaid（同一本地事务：订单已支付 + 出票 + CONFIRM 座位任务）
9. 退款：票级部分退款（refundRequestNo）→ 支付侧幂等退款 → 本地退款台账/票状态/额度 → 远程释放库存；旧整单退款仅 ADMIN 用于无票订单
10. 跨服务远程步骤（库存预占/释放/确认、支付/退款、通知）失败 → 请求状态机/持久任务/重试 + 对账；交易链路没有 Kafka/旧 Outbox，通知有独立 Outbox/RabbitMQ
11. 对账：订单/库存/支付互证，只报告不改数；反向丢单任务兜底
```

**先看一条最重要的时序**

```mermaid
sequenceDiagram
    autonumber
    participant C as 客户端
    participant O as 交易核心（order 应用服务）
    participant T as 票务模块（同进程）
    participant P as 节目服务（远程）
    participant DB as MySQL（ShardingSphere）
    participant PAY as 支付服务（远程）
    C->>O: POST /api/order/orders（clientToken）
    O->>T: 本地准入：风控 / 验证码 / 限购额度预占
    O->>DB: INSERT d_order_request（user_id + client_token 唯一）
    O->>O: claim REQUESTED 租约，检查截止时间
    O->>P: Feign 预占库存（orderNumber）
    P-->>O: 单价/总额/座位/余量
    O->>DB: 本地事务：请求 CREATED + 写订单/明细/购票人
    O->>O: 写 Redis 超时关单队列
    O-->>C: 返回持久化订单；并发/未提交时 pending=true
    Note over O,DB: 后续支付成功 → 同一本地事务更新订单已支付并出票（TicketIssuanceService）
```

#### 4.1 模型与状态机

**目标**：先不写代码，能画出表关系、主键/唯一键、状态流转与快照边界。

- 三组核心表（完整 DDL 见 `sql/02_ticket_program.sql`、`sql/03_ticket_trade.sql`、`sql/04_ticket_pay.sql`）：
  - 节目（`ticket_program`）：`d_program`、`d_program_group`、`d_program_show_time`、`d_ticket_category`、`d_seat`、`d_stock_log`、`d_stock_reservation`、`d_stock_cache_task`；
  - 交易（`ticket_order_0/1`）：订单分片表 `d_order`、`d_order_item`、`d_order_ticket_user`、`d_order_request`、`d_order_refund_ledger`、`d_order_stock_task`、`d_reconcile_record`；票务单表（`ticket_order_0`，`!SINGLE`）`d_ticket`、`d_ticket_quota_holder`、`d_ticket_quota_account`、`d_ticket_quota_identity`、`d_ticket_purchase_rule`、`d_risk_rule`、`d_risk_blacklist`、`d_risk_decision`、`d_ticket_verify_log`、`d_ticket_verifier_assignment`、`d_ticket_refund`、`d_ticket_change`；
  - 支付（`ticket_pay_0/1`）：`d_pay_bill`、`d_refund_bill`、`d_pay_order_notification`、`d_mock_refund`。
- **快照**：订单保存节目标题、场馆、场次、票价、购票人信息、座位信息；之后节目改价/改名/改座位不会改历史订单。购票人归属与证件号在用户服务（`ticket_user`），订单只存下单时快照。
- **关键业务键**：`d_order.order_number` 唯一；`d_order_request(user_id, client_token)` 唯一；`d_stock_log(order_number, type)`/`operation_id` 唯一；`d_pay_bill.out_order_no` 唯一；旧整单退款 `d_refund_bill` 按订单唯一/票级按 `out_order_no`（refundRequestNo）唯一；通知表按 `(order_number, operation)` 唯一。这些唯一键是幂等的最后一道防线。
- **单号规则**：订单号 = 雪花号 + `userId % 10000` 的末 4 位（分片基因）；支付单 `P + 订单号`；旧退款单 `R + 订单号`；票级退款请求号由交易核心生成并带订单号末 4 位分片基因。
- **订单状态**（`OrderStatus` / `Order` / `OrderStateMachine`）：`1 NO_PAY` → `2 CANCEL`（用户取消/超时）；`1 NO_PAY` → `3 PAID`（支付成功且未过期）；`3 PAID` → `4 REFUNDED`（整单或全部票退款）或 `5 PARTIALLY_REFUNDED`（部分票退款）。合法跳转还必须通过数据库 CAS（`WHERE status = 期望值`）与 `version` 更新，防止并发覆盖。
- **票务状态**：电子票 `1 可入场 / 2 已核销 / 3 退款中 / 4 已退款 / 5 改签处理中`；额度占位 `HELD / CONFIRMED / RELEASED`；退款/改签申请各自有“处理中/成功/失败”与重试次数、下次重试时间。
- **支付单/退款单状态**：支付单 `1 待支付 / 2 已关闭 / 3 已支付 / 4 已退款`；退款单 `1 处理中 / 2 成功 / 3 失败`。支付单与订单状态独立维护，最终靠通知/重试与对账收敛。
- **读代码**：`ticket-api/ticket-order-api` 的 `OrderStatus`；`order/domain/model/Order.java`、`OrderRequest.java`、`OrderStockTask.java`、`OrderRefundLedger.java`；`order/domain/service/OrderStateMachine.java`；`ticket/domain/model/Ticket.java`、`TicketRefund.java`、`QuotaHolder.java`；`pay/domain/model/PayBill.java`、`RefundBill.java`；`sql/03_ticket_trade.sql`、`sql/04_ticket_pay.sql`。

**验收**：画状态图；说出每张辅助表的职责（请求/退款台账/库存任务/通知/对账/缓存任务/票务额度）；解释为什么订单要存快照；解释“已取消订单又收到支付”为什么需要自动退款而不是把订单改回已支付。

#### 4.2 幂等、准入、预占与库存：不重复、不超卖

**目标**：能解释同一 `clientToken` 并发、不同参数复用 token、库存竞争、座位竞争、取消/重复释放五种情况的处理，并能指出对应 SQL/类。

- **订单入口**：`OrderServiceImpl#create` 做跨字段校验（购票人数量=票数、去重、座位模式与座位数匹配）后调用 `OrderCreationService#create`；`createPayment/cancel/markPaid/markRefunded` 也都在这里做归属、金额、过期与幂等校验。
- **本地准入**（`OrderAdmissionService` → `PurchaseAdmissionService`）：与票务合并后不再是远程 Feign 调用。它校验用户/购票人（远程 user）、风控规则/黑名单/设备、验证码挑战，并按账号/证件维度原子预占实名限购额度；同一订单号重复准入幂等，只释放 HELD 占位。准入失败直接抛出，不会继续扣库存或落单。
- **请求表与幂等**（`OrderCreationService`）：
  - 先调用本地准入，再查 `d_order_request`，并兼容历史 `d_order.client_token`；没有则 `saveRequest` 插入（唯一键 `(user_id, client_token)`；并发插入冲突捕获 `DuplicateKeyException` 后重读并释放孤儿订单号的额度）。
  - 请求保存 `commandJson` 与 SHA-256 `fingerprint`；同一 token 不同参数 → 40900（`CONFLICT`）。
  - `REQUESTED → CREATED`；失败走 `REQUESTED → COMPENSATING → FAILED`（必要时先释放额度/库存）；`FAILED` 是粘性终态，用户需换新 token。
  - `claim` 用租约（约 30 秒）防止多实例重复执行；请求有 5 分钟截止时间；`@Scheduled retryRequests` 每秒重试到期的 REQUESTED/COMPENSATING。
- **预占**（`OrderReservationService`）：校验购票人属于当前用户（远程 user）→ 取节目（远程 program）→ `ProgramClient.deductStock` → 用库存服务返回的价格/座位/总额构建订单快照对象。失败时 `OrderAdmissionService.release` 释放本地额度，`OrderCreationService` 状态机补偿远程库存；远程调用都在数据库事务之外。
- **库存权威在节目服务**（`StockDbService`）：
  - `deduct` 在一个 `READ_COMMITTED` 事务里：按订单号锁定预占记录（`d_stock_reservation` 的插入/重复键更新），查是否已释放、是否已有扣减流水；有则校验参数并重放，无则校验在售/归属，`UPDATE d_ticket_category SET remain_stock = remain_stock - ? WHERE remain_stock >= ?`；锁座（唯一约束/行锁）；写 `d_stock_log`（`order_number + type` 唯一）；登记缓存任务。
  - 座位模式：`NONE` 只扣票档；`SPECIFIC` 校验指定座位；`AUTO` 优先同排连续座位。三种模式走同一个库存事务。
  - `release`：只有“有扣减流水且尚未释放”才回补；回补余票（不超总库存）、释放座位、写 RELEASE 流水；最后标记已释放，挡住迟到扣减。
  - `confirm`：只把该订单锁定的座位改为已售，不改余票（下单时已扣）。
  - 为什么防超卖：条件更新由数据库行锁串行化，`remain_stock >= ?` 不成立时更新 0 行；同一订单的预占/释放由预占记录行锁串行化；库存流水唯一键阻止重复扣/释；`markReleased` 防“订单已释放后迟到扣减又占票”。
  - Redis 的角色：座位图/余票展示缓存与视图刷新任务、延迟队列；`StockReconcileJob` 只比较 Redis 与 DB 并告警，不反向覆盖。**扣库存写路径只在 `StockDbService` 的数据库事务里完成，不要改成 Redis 原子扣减**。
- **票务单表与本地事务**：下单落单时 `OrderPersistenceService.completeLocal` 在一个事务内写请求状态与订单/明细/购票人；票务额度表在同一 ShardingSphere 数据源（`!SINGLE` 到 ds_0），因此准入/额度/订单在同一个本地事务语义内；远程 program 仍可能失败，靠请求状态机与库存任务补偿。
- **读代码**：`order/application/OrderServiceImpl.java`、`OrderCreationService.java`、`OrderReservationService.java`、`OrderAdmissionService.java`、`OrderPersistenceService.java`；`ticket/application/PurchaseAdmissionService.java`、`QuotaReservationService.java`；`program/application/StockDbService.java`、`StockServiceImpl.java`、`SeatServiceImpl.java`；`sql/03_ticket_trade.sql` 中 `d_stock_log` 等唯一键（在 `02_ticket_program.sql`）。
- **动手 / 验收**：
  - 同一用户同一 `clientToken` 并发两次（相同参数）：只产生一个 `orderNumber`、一行请求、一条 DEDUCT 流水；相同 token 改参数：40900。
  - 让 8 个买家抢 3 张票：3 单成功，其余失败码以 `ResultCode` 为准；同一座位并发只一人成功；同一证件并发下单只成功一单（额度唯一/条件更新）。
  - 取消订单：多一条 RELEASE、余票回到原值；重复取消/重复释放无副作用；支付后座位从锁定变已售；退款后释放。
  - 参考测试：`OrderReservationServiceTest`、`OrderPaymentTest`、`ConcurrencyIT#checkStockContention/checkSeatContention/checkExpiredPayment`、`TicketIT#verifyQuotaConcurrency`、`CommerceIT`。

**注意**

- 本地事务只覆盖交易核心自己的库表；远程 program/pay/user 调用不参与事务，靠状态机 + 持久任务 + 重试 + 对账收敛，不使用 XA。
- `OrderRequest.FAILED` 之后不能“重试到成功”；换新 token 是预期行为。
- 票务限购额度（`d_ticket_quota_*`）和风控决策与订单同进程同数据源；不要把它们再拆回远程调用。
- 此阶段的测试会真实改库/扣库存，只在本地或测试环境跑。

---

#### 4.3 请求状态机、超时与跨服务补偿：把失败当成常态

**目标**：能回答“库存在哪一步扣的、订单在哪一步落的、中间任何一步崩了会怎样”，能读懂请求状态/库存任务/对账表的关系，并说明为什么合并后不再需要 Kafka/旧 Outbox，以及通知为什么仍保留 Outbox。

- **为什么需要请求表（而不是发件箱）**：
  - 票务准入/额度与订单已本地事务化；但库存仍在远程 program 服务。如果扣完库存、订单尚未落库就崩了，需要能按 `clientToken` 恢复或释放库存。
  - `d_order_request` 持久化“用户想下什么单”和推进状态（幂等 + 远程预占补偿）；订单落库与请求状态在同一个本地事务（`completeLocal`），不再需要“先把事件写成 Outbox 再异步落单”的消息队列。
- **请求状态推进**（`OrderCreationService` + `OrderPersistenceService`）：
  - `REQUESTED`（已登记，待预占）→ 预占成功 → `CREATED`（订单与明细/购票人已落库、票务额度已占）；请求保存 `fingerprint`/`commandJson`。
  - 预占不可重试失败 / 请求超时 → `COMPENSATING` → 本地释放额度 + 远程释放库存 → `FAILED`；`OrderCreationService.retryRequests` 负责把到期的 REQUESTED/COMPENSATING 继续推进。
  - `OrderPersistenceService.completeLocal`：同一事务里 `request CREATED + d_order/d_order_item/d_order_ticket_user`；随后把订单号放进 Redis 超时队列。并发时若 transition 影响 0 行，返回空，客户端读已存在的订单。
- **幂等与并发**：请求唯一键 + fingerprint + claim 租约；`d_order` 订单号唯一；同一请求重复推进不会写两份订单。
- **超时关单**（`OrderTimeoutApplicationService`、`OrderStockTaskJob`、`RedisOrderDelayQueueRepository`）：
  - 每 10 秒合并两路到期订单：数据库 `findExpired`（兜底）+ Redis ZSet（低延迟）；逐个按订单号重新读取，`cancelExpired` 用 CAS 取消（`WHERE status=1 AND expire_at<=now`），失败忽略（已被支付/取消）。
  - 取消成功不直接远程释放库存，而是在同一事务里写 `d_order_stock_task`（RELEASE）；`OrderStockTaskJob` 每秒领取任务，调节目服务 `releaseStock`/`confirmSeats`，成功才删除任务，失败保留重试。`claim` 有约 15 秒租约。
  - 因此：Redis 丢了延迟队列有 DB 扫描；释放调用失败有持久任务；重复释放由库存流水/预占状态幂等。
- **读己之写**：请求线程落库后直接读订单；并发或未提交时返回 `pending=true` 的占位订单，前端订单页继续轮询 `/status`。`failureCode` 表示失败原因。
- **旧 Kafka/旧发件箱已移除**：当前代码不存在 `OrderOutboxService`、`OrderOutboxRelayJob`、`OrderCreateConsumer`、`OrderMessagingConfig`、DLT、`d_order_event`/`d_order_paid_event`；原“异步落单 + 同步降级 + 判死补偿”由本地事务 + 请求状态机 + 持久库存任务 + 对账替代。通知中心另有 `d_trade_notification_outbox`，不要把它与旧交易发件箱混为一谈（ADR-0003/0004）。
- **读代码**：`order/application/OrderCreationService.java`、`OrderPersistenceService.java`、`OrderAdmissionService.java`、`OrderTimeoutApplicationService.java`、`job/OrderStockTaskJob.java`、`job/ReverseStockReconcileJob.java`；`order/domain/model/OrderRequest.java`、`OrderStockTask.java`；`order/infrastructure/cache/RedisOrderDelayQueueRepository.java`；`ticket/application/TicketIssuanceService.java`（支付成功出票的本地事务入口）。
- **动手 / 验收**：
  - 把订单 `expire_at` 改到过去，等超时任务取消；检查 `d_order_stock_task` 的出现与删除、`d_stock_log` 的 RELEASE、余票回补。
  - 停掉节目服务后下单/取消：下单在远程预占处失败并进入请求状态机补偿；取消订单产生 `d_order_stock_task`，恢复 program 后 `OrderStockTaskJob` 补完（可用 `docker compose stop program-service` 演练）。
  - 设计问答：①库存已扣、订单落库前进程崩溃；②请求已 CREATED 但响应丢失；③远程库存释放一直失败；④重复点击/重试；分别说出靠什么恢复、为什么不会重复扣/重复单。
- **注意**：
  - 这里有三个不同的时间：请求截止（约 5 分钟）、订单支付超时（默认 10 分钟）、库存/通知重试间隔；不要混用。
  - 请求表、库存任务、支付通知都是“状态 + 重试时间 + 错误信息”的持久待办，不要为了“干净”在完成后直接删行；重试幂等依赖业务键与 CAS。
  - 外部副作用（支付渠道、退款渠道）永远在数据库事务之外；本地事务只覆盖交易核心自己的表。

#### 4.4 支付、回调、退款与通知：钱和票最终一致

**目标**：能画出支付成功、取消后收到支付、票级退款成功三条时序，解释每张通知表/退款任务表为什么存在。

- **支付单幂等**（`PaymentServiceImpl`）：支付单号固定为 `P + 订单号`，`out_order_no` 唯一；并发创建时捕获 `DuplicateKeyException` 后读取先落库的那张；重复调用还要校验用户/金额不变且仍待支付。渠道抽象 `PaymentChannel`：`MOCK` 只在 local/test profile 注册；`ALIPAY` 默认关闭，开启后提供公钥模式 RSA2 的 page.pay、trade.query、trade.refund、refund.query 与回调验签（自实现协议客户端，无官方 SDK），并有一个基于 `next_query_time/query_count` 的支付查单补偿任务。创建支付前订单状态与过期时间都要校验（通过 OrderClient 调交易核心）。
- **支付回调**（`PaymentCallbackServiceImpl` + `MockPaymentCallbackController` / `AlipayCallbackController`）：Mock 入口 `POST /api/pay/callback/mock`；支付宝入口 `POST /api/pay/callback/alipay`，先做 RSA2 验签并核对 `app_id`/订单号/渠道交易号/金额，再查支付单并做 CAS 确认，同一事务写入 `PAID` 通知。重复回调靠支付单 CAS + 通知 claim 幂等。回调成功不等于订单已更新，通知由 `PayOrderNotificationService` 至少一次重试送达交易核心；回调丢失时 `AlipayQueryCompensationJob` 会主动查单补偿。
- **通知表**（`d_pay_order_notification` + `PayOrderNotificationService`）：按 `(order_number, operation)` 唯一；定时任务每秒领取（约 15 秒租约）；`PAID` → 调交易核心 `markPaid`（再次校验订单号/金额/状态）；若订单已取消或支付超时（返回 `ORDER_STATUS_INVALID`），**先持久化原路退款申请**再确认通知；`REFUNDED` → 调交易核心 `markRefunded`（旧整单退款）成功后确认。通知失败保留并重试。
- **交易核心支付回写**（`OrderServiceImpl#markPaid`）：`@Transactional` 内校验状态、CAS 订单已支付、写 CONFIRM 库存任务，并调用票务 `TicketIssuanceService.issue` 在同一事务内逐票插入 `d_ticket`、确认额度占位（按订单号幂等）。出票失败会回滚订单状态，由支付通知重试继续推进；订单之后被取消/过期则下次通知返回 `ORDER_STATUS_INVALID` 触发自动退款。**订单已支付与出票不再经 Kafka，二者同成同败**。
- **票务出票兜底**：`TicketOrderReconcileService` 定时巡检本地已支付订单：无票且无准入占位的历史订单幂等补票；有准入占位且支付超过阈值仍无票的订单自动发起整单退款；管理端 `/ticket/admin/backfill` 可人工补票（不给退款处理中/已成功的订单补）。
- **票级退款**（`TicketRefundService` + 支付侧 `RefundServiceImpl`）：
  - `POST /ticket/tickets/{ticketCode}/refund` 先试算手续费、冻结票（可入场→退款中）并写 `d_ticket_refund`（处理中）；随后按顺序执行：支付服务 `POST /internal/refunds`（带 `refundRequestNo`，按请求号幂等做部分退款；支付侧按订单累计处理中+成功金额不得超过实付）→ 节目服务 `POST /internal/programs/stock/ticket-release`（按 `operationId` 幂等释放该票库存/座位）→ 本地释放已确认限购额度、写订单退款台账（`d_order_refund_ledger`，累计 `refunded_amount`/`refunded_ticket_count`，订单进入部分退款或已退款）→ 票标记已退款。支付成功但后续远程步骤失败时票保持“退款中”，由 `TicketRefundRetryJob` 用同一请求号幂等重试；只有支付服务明确失败才恢复可入场。
  - 支付侧退款：申请先落 `d_refund_bill`（处理中），`claim` 租约执行；按订单聚合原订单支付 + 改签补款支付的可退余额，单张支付单可覆盖时保持单退款单，跨多张时创建聚合父请求 + 子退款单（父行只汇总状态、不调渠道；子单各自绑定支付单渠道并幂等重试，已成功子单不重发）。**先向渠道查询退款结果，再决定是否发起退款**（`queryRefund` → 不存在才 `refund`，PENDING 等下次重试）；成功后 `confirmChannel` 置退款成功，旧整单退款才把支付单 3→4 并写通知；渠道明确失败标记失败，不自动重试失败单。Mock 渠道用 `d_mock_refund` 表记录/查询结果，验证同一退款号不能换金额、重复退款不重复退钱。
  - 旧整单退款 `POST /api/pay/refunds`：仅 ADMIN、无票历史订单；`R + 订单号` 唯一、一单一次；成功后通知交易核心 `markRefunded` 并释放整单库存。已出票订单走票级退票流程。
- **改签补差价/退差价**（`TicketChangeService`）：可入场且未改签过，开演前 2 小时前办理；同节目任意可售场次/票档，服务端重算差价 `目标价-当前价`；冻结票→写改签申请→远程 program 扣目标库存（`CHD-<changeNo>` 幂等）→本地迁移额度；补款时创建独立 `CHANGE_DIFF` 支付单并进入待补款（默认原渠道、可切换，默认 10 分钟超时），由 `TicketChangeRetryJob` 轮询支付状态；补款成功/无需补款后释放原库存（`CHR-<changeNo>`）、替换票面（含票价）、改签次数+1、改签成功并写订单补款台账；退差在换票成功后独立发起退款子流程并持久重试；超时撤销恢复原票，迟到支付自动退款；订单净实付=原实付+补款成功-退差成功，退款上限/全退判定按净实付，退差不计退票张数/不改订单退款状态。
- **读代码**：`pay/application/PaymentServiceImpl.java`、`PaymentCallbackServiceImpl.java`、`RefundServiceImpl.java`、`PayOrderNotificationService.java`、`RefundPersistenceService.java`、`PaymentChannelRegistry.java`、`pay/domain/channel/PaymentChannel.java`、`MockPaymentChannel.java`、`AlipayPaymentChannel.java`、`MockPaymentCallbackController.java`、`PayController.java`；`ticket/application/TicketRefundService.java`、`TicketChangeService.java`、`TicketIssuanceService.java`、`TicketOrderReconcileService.java`、`TicketRefundRetryJob.java`、`TicketChangeRetryJob.java`；订单侧 `OrderServiceImpl`、`OrderRefundService`、`OrderStockTaskJob`。
- **动手 / 验收**：
  - 连续投递 5 次同一 Mock 支付回调（`tools/chaos/duplicate-pay-callback.ps1` 或 Swagger），支付单/订单只成功一次，库存只 CONFIRM 一次，电子票不重复。
  - 创建订单后取消，再投递支付回调：订单保持已取消，退款申请出现，最终支付单/退款单状态正确（或进入可重试状态）。
  - 支付→退票：票状态/额度/订单退款台账本地一致，远程 pay/program 成功；故意停 pay 或 program 后发起退票，观察退款任务重试与恢复后的补偿结果。
  - 把订单 `expire_at` 设到过去，再发起支付/回调，观察自动退款；连续发起两次退票，只有一张退款单、库存只释放一次。
  - 参考：`CommerceIT` 的支付/退款断言、`TicketIT` 的退改/核销断言、`check-consistency.sql` 的 A2/A2B。
- **注意**：
  - 支付单、订单、退款单、通知表各有自己的状态与重试；“支付成功”与出票在交易核心本地事务内一致，但与支付渠道/通知仍是最终一致。
  - 不要在生产/真实渠道上练习重复回调；本地用 Mock。支付宝沙箱只在显式配置凭据与公网 `notify_url` 后开启，验签、金额核对、退款查询和查单补偿已有离线测试与文档（`docs/alipay-integration.md`）。
  - 退款是金额敏感操作，重点看“校验什么、谁先落库、重试是否幂等”。

#### 4.5 对账与反向兜底：不一致时如何发现

**目标**：理解“对账只报告、不自动改数”的原则，以及 6+1 类 finding 的语义。

- **主对账**：`ReconcileServiceImpl` 按时间窗 + keyset 扫描订单，调用库存/支付/退款证据；`ReconcileClassifier` 输出：
  - `MISSING_DEDUCT`（应扣未扣）、`MISSING_RELEASE`（应释未释）、`PAY_BILL_MISSING`（已支付/已退款无支付单）、`PAY_STATUS_MISMATCH`（订单与支付状态不一致）、`AMOUNT_MISMATCH`（金额不一致）、`UNKNOWN`（依赖失败/数据不足，不能当“没问题”）。
  - 写入 `d_reconcile_record`（与订单同分片），并打点指标；依赖查询失败降级为 UNKNOWN，不中断整轮扫描。`ReconcileJob` 默认 30 分钟跑一次，`RedisLock.runScheduled` 保证多实例只有一台执行。
- **反向对账**：`ReverseStockReconcileJob` 每分钟扫描“未释放的扣减流水”，反查订单与请求：已失败请求（FAILED）触发释放；找不到可确认订单/请求的记录 `ORPHAN_DEDUCT`（库存泄漏）；其余在途状态等待收敛。它有自己的游标（Redis）。
- **库存视图对账**：节目服务 `StockReconcileJob` 对比 Redis 余票/座位视图与数据库，只告警不强改；修复靠重放流水/重建视图与人工确认。
- **票务侧巡检**：`TicketOrderReconcileService` 检查本地已支付订单的缺票/出票超时（补票或自动退款）；`QuotaExpiryJob` 回收过期额度占位。
- **读代码**：`order/domain/reconcile/ReconcileClassifier.java`、`ReconcileFindingType.java`、`ReconcileSnapshot.java`；`order/application/ReconcileServiceImpl.java`；`order/application/job/ReconcileJob.java`、`ReverseStockReconcileJob.java`；`program/application/job/StockReconcileJob.java`；`ticket/application/TicketOrderReconcileService.java`；`ReconcileClassifierTest`；`ReconcileAdminController`。
- **动手 / 验收**：读 `ReconcileClassifierTest` 的用例；在本地造一条“有扣减流水、无订单、无释放”的数据后触发 `POST /api/order/admin/reconcile`（或等任务），查 `d_reconcile_record`；人为让依赖服务不可用，确认出现 UNKNOWN 而不是误报；能解释 A1–A4 断言分别验证什么（SQL 在 `tools/chaos/check-consistency.sql`；A5 发件箱断言已随 Kafka 移除）。
- **原则问答**：为什么不自动按“多数派”修数？UNKNOWN 为什么不能当通过？“反向对账”和“正向对账”的扫描方向有什么区别？

#### 4.6 故障场景 → 机制速查表（本阶段最重要的复盘）

| 如果发生… | 现在的机制 | 验证方式 |
|---|---|---|
| 用户重复点击/网络重试 | `clientToken` 唯一请求表 + 参数指纹 + 结果复用；DB 唯一键最后兜底 | 同 token 并发请求 |
| 本地准入后请求落库前崩溃 | 额度占位有 `expire_at`，`QuotaExpiryJob` 回收；重复请求走唯一键 | 读 `PurchaseAdmissionService`/`QuotaExpiryJob`；模拟超时 |
| 库存已扣、订单落库前崩溃 | 请求处于 `REQUESTED`，巡检按截止时间重试预占或进入 `COMPENSATING` 释放额度/库存 | 读 `OrderCreationService.retryRequests`；模拟超时/失败 |
| 订单落库后响应丢失 | 客户端用同一 `clientToken` 重试 → 返回已 CREATED 的订单；或凭订单号轮询 | `CommerceIT` / `ConcurrencyIT` |
| program 库存服务不可用 | 下单在远程预占处失败，返回明确错误；取消/支付后的释放/确认落 `d_order_stock_task` 持久重试 | 停 program 后下单/取消，恢复后看任务 |
| 支付回调重复/乱序 | 支付单 CAS + 通知表至少一次 + 交易核心订单 CAS + 本地事务出票幂等 | `duplicate-pay-callback.ps1` |
| 取消后收到支付 | 支付通知调用 `markPaid` 得到 `ORDER_STATUS_INVALID` → 先持久化退款申请再确认通知 → 自动原路退款 | 取消后回调 |
| 退款/改签远程步骤失败 | `d_ticket_refund`/`d_ticket_change` 持久任务重试；支付侧固定退款号 + 先查后退；库存 `operationId` 幂等 | 停 pay/program 后发起退票/改签 |
| 支付通知失败 | `d_pay_order_notification` 重试；订单/出票回滚后等通知重试 | 停交易核心后回调 |
| 库存释放调用失败 | `d_order_stock_task` 持久任务，`OrderStockTaskJob` 重试；库存侧再次幂等 | 停节目服务观察任务 |
| 长期不一致/丢单 | 正反向对账、A1–A4 断言、指标与告警；只报告/有边界地补偿 | 对账接口 + 断言脚本 |
| Redis/ES/Nacos 故障 | 延迟队列降级 DB 扫描；ES 降级 MySQL；Nacos 用本地 yml（启动后恢复需重启） | 停组件演练 |
| AI 无 Key / MCP 不可用 | 规则助手返回检索原文；其它助手明确提示；运维助手降级本地 OpsTools | S6 |

**这一张表就是 S4 的验收标准**：合上文档，随机抽一行，能讲清“谁先写、谁重试、谁兜底、幂等键是什么”，才算真正学完交易链路。

---

### S5 并发、分片与可靠性验证（5–7 天）

**目标**：把"为什么这样设计"变成可测量的事实：能推导任意订单的路由，能跑集成/并发/容量/故障验证，能读懂结果而不是只看 QPS。

**先修**：S4；MySQL 事务与索引；Redis 基础。

**学什么**

1. **只分订单和支付**：订单是随交易量线性增长、写多读多的表；节目以缓存/ES 读为主，用户是"按手机号/邮箱/ID 点查"且要跨分片保证唯一，收益为负。所以用户库/节目库单库，订单 2 库×4 表，支付 2 库×2 表。
2. **分片基因**：订单号末 4 位 = `userId % 10000`；订单相关表都以 `order_number`/`user_id` 为分片键，表 = 基因 % 4、库 = (基因 / 4) % 2；支付单/退款单表 = 基因 % 2、库 = (基因 / 2) % 2；`P`/`R` 前缀不参与计算，所以同一订单的订单、支付、退款落在同库同表组。**按用户查**与**按订单号查**路由一致。
3. **唯一索引为什么仍然成立**：同一个业务键（订单号、`client_token`、`out_order_no`）的分片基因一致，必然落同一张物理表，单表唯一索引即全局唯一；`client_token` 查询必须带 `user_id`。
4. **没有 XA/分布式事务**：交易核心内按分片/单表本地事务提交（订单、票务额度/出票可同库同事务）；跨服务只剩 program 库存与 pay 支付，靠请求状态机、持久任务、通知重试、退款/改签重试与对账收敛。
5. **路由代价**：不带分片键的 SQL 会广播到所有物理表（如定时任务 `findDue`、`findExpired`、对账分页、支付通知扫描）；这是可以接受的运维/后台代价，但**不要把广播查询放进热路径**。在线写路径必须带分片键。
6. **实现位置**：`ticket-common-sharding`（属性 → YAML 规则 → DataSource，支持 `single-tables` 生成 `!SINGLE` 规则）、`CompositeModShardingAlgorithm`、`ShardingYamlBuilder`、`ShardingDataSourceConfig`；服务侧 `ticket.sharding` 配置（票务单表列在 `single-tables`，固定到 ds_0）；`single-db` profile 关闭分片用于对比/排障；单库回退建表脚本在 `sql/single-db/`（已同步票务单表并移除发件箱表）。
7. **验证体系**：
   - 单元：`CompositeModShardingAlgorithmTest`、`ReconcileClassifierTest`、`OrderReservationServiceTest`、`TicketRefundPolicyTest`、`RiskRuleEngineTest` 等；
   - 集成（Docker/Testcontainers）：`ConcurrencyIT`（库存/座位竞争、过期支付、限流预算等）、`CommerceIT`（经网关注册→登录→下单→支付→退款，核对流水与追踪）、`TicketIT`（额度并发/重复核销/补票/退改互斥）、`RedisLuaIT`（Lua 边界）、`CapacityIT`（容量，需 `-Dticket.benchmark=true`）；
   - 压测：`tools/loadtest/LoadTest.java`（read-programs / order-create / mixed；p50/p95/p99、业务码分类；多账号）；`tools/loadtest/start-chain.ps1`；
   - 故障演练：`tools/chaos/*`（停 Redis、重复支付回调、一致性断言 A1–A4、基线对比；Kafka 场景已移除）；
   - 断言：`tools/chaos/check-consistency.sql` / `assert-consistency.ps1`。A1/A1B 超卖、A1C 余量越界、A2/A2B 支付与订单、A3 丢单、A4 取消/退款缺释放（A5 发件箱断言随 Kafka 移除）；断言有误报缓冲窗口（如 A2 60 秒、A4 5 分钟），基于基线只判"新增违规"。
   - 项目记录：`docs/performance.md` 中的历史测量（409 笔并发下单零超卖、读 651 QPS 等）测于旧架构/特定环境，仅作对比，不是当前 HEAD 的硬件承诺；当前架构尚未按同一口径重新压测，先复现方法再引用数字。
8. **关键取舍**：为什么不用 XA？为什么把 `client_token` 放请求表而不是 Redis SETNX？为什么"至少一次 + 幂等"比追求 exactly-once 现实？为什么对账不自动改数？为什么长事务里不远程调用？

**按顺序读**

- ★ `common-sharding/.../CompositeModShardingAlgorithm.java`、`ShardingYamlBuilder.java`、`ShardingProperties.java`、`ShardingDataSourceConfig.java`；`CompositeModShardingAlgorithmTest`；
- ★ `ticket-services/ticket-trade-service/src/main/resources/application.yml`、`ticket-services/ticket-pay-service/src/main/resources/application.yml` 的 `ticket.sharding` 段（对照表名/分片键/single-tables）；`sql/03_ticket_trade.sql`、`sql/04_ticket_pay.sql` 的物理库表与唯一键；
- ★ `order/infrastructure/persistence/mapper/OrderMapper.java`（CAS）、`OrderRequestMapper.java`（唯一键/claim/transition）、`OrderStockTaskMapper.java`（持久任务）；`pay/.../mapper/PayBillMapper.java`、`RefundBillMapper.java`、`PayOrderNotificationMapper.java`；
- ★ `ticket-integration/src/test/java/com/ticket/integration/ConcurrencyIT.java`、`CommerceIT.java`、`TicketStack.java`；`tools/chaos/check-consistency.sql`；
- `docs/performance.md` 的 §1、§3、§4、§6、§9；`docs/chaos.md` 的 §2–§5、§7；`tools/README.md`；`tools/loadtest/LoadTest.java` 的用法/统计口径。

**动手 / 验收**

- 任取几个订单号，手算"库/表"；到数据库确认数据确实在算出的物理表里；试算 `P+订单号`、`R+订单号` 是否同基因。
- 跑 `mvn -B -ntp -pl ticket-framework/ticket-common-sharding -am test` 或直接看测试；能解释算法边界（取末 4 位、`P/R` 前缀自动忽略、无法解析时退化为广播）。
- 在本地跑 `ConcurrencyIT` 或 `CommerceIT`（需 Docker，先看 `ticket-integration/.../TicketStack.java` 的前置）；跑一次 `verify-matrix`/`check-secrets`。
- 用 `start-chain.ps1` 起全量/降级链路，跑 read-programs；有账号则跑 order-create/mixed。观察 `Retry-After` 与业务码；解释为什么不能把 429 当系统 bug（除非确实超限）。
- 按 `docs/chaos.md` 在**本地干净数据**上做一次 Redis 故障/重复回调演练（先记录基线）；恢复后跑断言，只接受"新增违规 0"。
- 验收问题：给定一个订单号，如何知道它去哪张表？票务单表为什么不会破坏本地事务？哪些查询会广播，为什么允许？为什么"单表唯一"能保证全局唯一？没有 XA 怎么保证最终一致？历史测试除了成功率还证明了什么（流水/库存/支付对应）？
- 参考：`OrderReservationServiceTest`、`OrderPaymentTest`、`ReconcileClassifierTest`、`CompositeModShardingAlgorithmTest`、`RedisLuaIT`、`TicketIT`。

**注意**

- 开分片前先确认 `sql/` 按 01→07 初始化；架构收敛（2026-12-19）后库布局已变化，旧库需按 `deployment.md` 的“已有部署更新”迁移或重建（本项目允许重建数据库）；不要只改一个分片。
- 集成测试与容量测试依赖 Docker/Testcontainers 与资源；`CapacityIT` 默认不跑，需要显式开启；CI 是 `-Pintegration verify`。
- 压测会被默认限流拦截，也会真实扣库存；先读 `docs/performance.md` 的环境/口径，别拿不同配置的数字直接比较。
- 演练/压测只用于本地或测试环境；脏数据的断言可能命中历史违规，脚本用"基线/恢复后/新增"来区分，但正式演练建议从干净库开始。
- `docs/chaos.md` 的预期行为以当前代码校订；其中历史实测记录按日期标注，复现时以 `tools/chaos` 脚本和当前代码为准。

---

### S6 AI Agent：让模型调用业务，但可控、可降级、可评测（7–10 天）

**目标**：能画出一次 AI 聊天的完整调用图；能解释工具/ RAG / MCP 各自解决什么；能跑评测并用它判断改动是否退化。

**先修**：S1/S4 的接口调用链；JSON/SSE；Spring AI 基础概念（ChatClient、`@Tool`、VectorStore）；不用先学大模型原理。

**学习顺序（AI-1 → AI-7）**

> 本节接口路径默认经网关（前缀 `/api`）；服务内路径为去掉 `/api` 后的路径。`ChatRequest` 的助手字段是 `type`（`assistant` / `rule` / `ops`），不是 `assistantType`。

1. **入口与编排**（`AgentChatController` + `ChatServiceImpl`）：三个助手共用流式接口 `POST /api/agent/chat`（SSE：`message` 增量、`done` 结束）与同步接口 `/api/agent/chat/sync`；请求含 `type`、`model`、`message`、`chatId` 等。`ChatServiceImpl` 负责会话历史、模型选择、工具/RAG、降级、引用、trace 记录。先用 `/api/agent/chat/sync` 或前端体验一次，再按分支读代码。
2. **无 Key 降级**（`AiModelRegistry` + `ChatServiceImpl`）：Key 为空或 `dummy` 视为不可用；规则助手仍走混合检索并返回命中原文+引用（只有 `rag.version<2`、索引未就绪或向量异常才退回纯关键词）；其它助手返回明确的中文提示（`AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。`），不 500。`/api/agent/models` 能看可用状态。**先在没有 AI Key 的状态下把服务跑起来**，这是最容易被忽略的验收点。
3. **工具调用**（`TicketTools`、`TicketUserSelection`、`ToolAuditRecorder`）：5 个 `@Tool`：`searchPrograms`、`getProgramDetail`、`listTicketCategories`、`createOrder`、`getLatestOrder`；通过 `ticket-api` Feign 访问业务服务；多人购票要把姓名匹配到当前用户的购票人；`createOrder` 复用下单幂等 key；所有工具调用写 `d_operation_log` 审计。注意：这是**模型能触发的最有副作用的动作**，重点看入参校验、用户归属、幂等和审计，而不是看 prompt 文采。
4. **RAG 检索**（`KnowledgeBase`、`KnowledgeVectorIndex`、`HybridRetriever`、`LocalHashEmbeddingModel`、`AiRagConfig`、`RagResult`）：
- 知识库：2 篇 Markdown 规则（`src/main/resources/knowledge/`）切块；当前约 103 个片段；关键词用 BM25/同义词，向量用 `SimpleVectorStore`（内存，重启重建）。
   - Embedding：默认本地哈希（512 维、确定性、离线、**无语义泛化**）；可切 OpenAI 兼容 `text-embedding-v3`；远程初始化失败回退本地。
- 混合检索（v2 默认）：向量召回 + 关键词召回 → RRF 融合（`k=60`）→ 按覆盖率 0.45 / 标题 0.15 / 向量 0.40 加权重排；`rag.version=1`、索引未就绪或向量异常时退回纯关键词。参数在 `application.yml` 与 `HybridRetriever`。
   - 回答要求"片段未覆盖就说规则库未收录"；`CitationFormatter` 去重后附加最多 3 条来源；前端/测试都会用到引用。
5. **安全与稳定**（`GuardrailService`、`QueryRewriter`、`ModelCircuitBreaker`、`AiModelRegistry`、`AssistantPrompts`）：Prompt 注入/PII 脱敏、回答约束、查询改写；模型失败熔断（连续 3 次失败/30 秒冷却/半开探测），运行期自动回退可用模型。
6. **MCP 运维助手**：`ticket-agent-service` 用 Streamable HTTP 暴露指标/日志工具（Eureka 服务列表、健康、JVM/GC/线程/CPU、日志/trace 查询等）；agent 通过 `McpToolCatalog` 懒加载，失败冷却（约 30 秒）并降级到本地 `OpsTools`（服务列表/健康/JVM/日志/AI 调用链路，和 MCP 工具部分重叠、能力互补）；`/api/agent/observability/mcp` 可看连接状态/最近错误。先读 `McpToolCatalog` 与 `OpsTools`，再看 server 的工具实现。
7. **会话、可观测与评测**：
   - 表：`d_chat_session`、`d_chat_history`、`d_ai_trace`、`d_operation_log`；接口 `/api/agent/chat/sessions`、`/api/agent/observability/{today,traces,conversations,mcp}`。
   - 评测：当前主口径见 `docs/ai-eval.md` 顶部（冻结 100 题检索、146 题门槛校准、hard 40 端到端、统一 AGENT 40 场景）；历史本地哈希 41 题基线为 Recall@3=1.0000、MRR=1.0000、k=1 Recall=0.9756。`RagBaselineEvalTest` 不启 Spring、不连模型；`RagEmbeddingEvalTest` 需真实 embedding key；`AnswerQuality` 看拒答率/幻觉率；`POST /api/agent/admin/rag/eval`、`/api/agent/admin/rag/answer-quality` 是管理端入口（ADMIN）。
   - **诚实理解评测**：正式知识库只有 2 篇文档、103 个片段；当前主口径的冻结 100 题已参与门槛校准，不宣称严格盲测；hard 40 最新单次真实模型端到端两条链路均 40/40 拒答（仍受模型非确定性影响），本地哈希向量仍无语义能力；`docs/ai-eval.md` 只证明同口径回归可比较，不能证明生产 RAG 效果。写出这句话，比背指标更重要。

**按顺序读**

- ★ `agent/interfaces/rest/AgentChatController.java` 与 `agent/application/ChatServiceImpl.java`（先看入口分支：同步/流式、`type`、无模型、工具、RAG、降级、引用、trace）；
- ★ `agent/infrastructure/tool/TicketTools.java`、`agent/domain/tool/TicketUserSelection.java`、`agent/application/tool/ToolAuditRecorder.java`；
- ★ `agent/infrastructure/rag/KnowledgeBase.java`、`HybridRetriever.java`、`KnowledgeVectorIndex.java`、`RagResult.java`；`agent/infrastructure/config/AiRagConfig.java`、`rag/embedding/LocalHashEmbeddingModel.java`；
- ★ `agent/application/GuardrailService.java`、`CitationFormatter.java`、`QueryRewriter.java`；`agent/infrastructure/ai/AssistantPrompts.java`、`ModelCircuitBreaker.java`、`AiModelRegistry.java`；
- `agent/application/eval/RagEvaluator.java`、`AnswerQualityClassifier.java`、`AnswerQualityEvaluator.java`；`agent/interfaces/rest/AgentAdminController.java`；测试 `RagBaselineEvalTest`、`AnswerQualityEvalTest`、`TicketToolEvalTest`、`GuardrailServiceTest`；
- `agent/infrastructure/mcp/McpToolCatalog.java`、`agent/infrastructure/ops/OpsTools.java`；`mcp/.../OpsMcpTools.java`、`mcp/.../McpToolConfig.java`；
- `docs/ai-eval.md`；`README.md` 的 AI Agent 段；`docs/deployment.md` §6.6。

**动手 / 验收**

- 清空 `AI_API_KEY` 启动：规则助手返回原文+引用；其它助手有明确提示；`/api/agent/models` 仍可访问。
- 配置 Key 后：在 AI 页或 `/api/agent/chat/sync` 分别体验三个助手；`/api/agent/rag/search?q=退票手续费`（或类似）看检索模式与四项分数；`/api/agent/chat` 看逐字输出与 `done`。
- 停掉 `ticket-agent-service`：运维助手仍可用（降级 OpsTools），`/api/agent/observability/mcp` 显示最近错误；恢复后过冷却期再看。
- 修改一条规则/增加一道题，重跑 `RagBaselineEvalTest`；观察下限断言与输出。也可以试 `RAG_VERSION=1` 看纯关键词模式，再改回 2。
- 跑 `RagBaselineEvalTest` 的命令（仓库根）：
  `mvn -B -ntp -pl ticket-services/ticket-agent-service -am test "-Dtest=RagBaselineEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"`
  （如需离线仓库，按 `docs/ai-eval.md` 设置 `MAVEN_OPTS`。）
- 可选练习：给工具加一个只读查询并补审计/测试；或把 `McpToolCatalog` 的失败冷却时间改短，观察降级/恢复。
- 验收问题：一次聊天的完整路径是什么？RAG 两路召回与融合/重排各自解决什么？为什么默认 embedding 不是"真语义"？无模型时三种助手各自如何降级？MCP 不可用时为何还能回答？工具调用如何防止越权/重复下单？评测能说明与不能说明什么？

**注意**

- AI Key、embedding key 只放环境变量/未跟踪的 `docker/.env`；不要把真实 key 写进 prompt、知识库或受 git 跟踪文件。
- 运行时 embedding 与评测的 embedding 环境变量不同（评测用 `TICKET_AI_EMBEDDING_*`，见 `RagEmbeddingEvalTest`/`docs/ai-eval.md`），不要混用；用本地哈希时注意 512 维与无语义泛化。
- `SimpleVectorStore` 在内存，重启/增改知识库会重建；生产化应换持久化向量库，但这不是第一轮任务。
- `createOrder` 工具具有副作用，必须审计与幂等；任何"让模型直接调内部接口"的改动都要先过这四关：入参约束、用户归属、幂等、审计。
- 评测集小，不要向别人宣称"RAG 效果很好"；主口径看 `docs/ai-eval.md` 当前冻结 100 题、hard 40 端到端与 AGENT 40 场景，历史 41 题只作回归基线。

---

### S7 前端：作为网关的客户端，而不是另一门课（4–6 天）

**目标**：能看懂并安全修改主要页面；能解释登录态、错误处理、雪花 ID、pending 轮询、SSE 解析；把前端当作后端契约的"活文档"。

**先修**：Vue 3 基础、`fetch`/Promise、浏览器 DevTools。

**学什么**

1. **工程**：Vue 3 + Vite + vue-router 4，无 UI 组件库；`/api` 由 Vite 代理到 8080（`TICKET_GATEWAY_URL` 可覆盖）；`npm test`（node --test）与 `npm run build`。
2. **登录态**：不是 localStorage token（启动会清历史字段），而是 `credentials: 'include'` 携带 Cookie；启动时 `GET /user/me` 恢复用户，路由守卫按 `requiresAuth/requiresAdmin/guestOnly` 跳转。401/40100/40101 统一清状态、带 `redirect` 回登录，避免循环跳转。
3. **请求封装**（`http.js`）：统一 `/api` 前缀、拆 `{code,message,data,traceId}`、错误提示；解析前把超出 JS 安全整数范围的 19 位雪花 ID 转成字符串，页面统一按字符串处理（防"详情能开、下单传错 ID"）。
4. **选购流程**（`ProgramDetail.vue`）：节目 → 场次 → 票档 → 座位图；`SPECIFIC/AUTO/NONE`；购票人；生成/复用 `clientToken`；下单后若 `pending=true`，轮询 `GET /order/orders/{orderNumber}/status` 直到建单/失败；切换/关闭详情时取消未完成请求。
5. **订单/支付**（`Orders.vue`、`orderDetail.js`、`pay.js`）：状态筛选、详情、取消、Mock 支付；理解"支付回调后仍要轮询/刷新"。
6. **AI SSE**（`AiChat.vue`、`agent.js`）：用 `fetch` 读取 `text/event-stream`，按空行切分事件并处理 `message`/`done`，AbortController 支持停止；不是浏览器 `EventSource`（需要 POST + Cookie）。模型下拉来自 `/api/agent/models`，显示 MCP 状态。
7. **管理与监控**：`Admin.vue` 节目 CRUD/上下架、ES 重建/状态、限流规则、渠道；`Monitor.vue` 通过网关访问监控中心。当前管理端未覆盖所有 AI 运维接口，以实际页面为准。
8. **本地跨域**：本地 HTTP 需要 `BROWSER_ORIGINS` 包含 `http://localhost:5173`（及 `127.0.0.1`）且 `SESSION_COOKIE_SECURE=false`；生产使用 HTTPS 并将 Secure 设为 true。

**按顺序读**

- `frontend/README.md`；`frontend/vite.config.js`；`frontend/package.json`；
- ★ `frontend/src/main.js`、`App.vue`、`router/index.js`；
- ★ `frontend/src/api/http.js`、`auth.js`、`composables/useAuth.js`；
- ★ `frontend/src/views/ProgramDetail.vue`、`api/program.js`、`api/order.js`、`api/user.js`；
- ★ `frontend/src/views/Orders.vue`、`api/orderDetail.js`、`api/pay.js`；
- `frontend/src/views/AiChat.vue`、`api/agent.js`；`Login.vue`、`ProgramList.vue`、`Admin.vue`、`Monitor.vue`；
- `frontend/test/orderDetail.test.js`。

**动手 / 验收**

- 未登录直接访问 `/orders`/`/ai-chat` → 跳 `/login?redirect=...`；管理员页面用普通用户 → 被拦；退出后访问受保护页 → 401 跳转。
- Network 面板确认：请求带 Cookie（经 Vite 代理同源）、`/api` 前缀正确；`pending=true` 时看到轮询请求；切换/关闭时请求被取消。
- 在 AI 页体验逐字输出、停止生成、引用来源、模型不可用回退；断网/停后端看错误提示是否可操作。
- 做一个小改动（例如给节目列表加一个筛选/排序，或给订单页显示一个字段）并补一个纯函数测试（如 `orderDetail` 的轮询/取消逻辑）；`npm test`、`npm run build`。
- 验收问题：为什么前端用 Cookie 而不是 localStorage？19 位 ID 为什么会出错、怎么避免？下单重试如何保证不重复？SSE 如何解析与取消？为什么页面能打开但接口 404（代理/后端未起）？
- 参考：`frontend/README.md` 的"关键约定"、`frontend/test/orderDetail.test.js`。

**注意**

- 后端必须先启动；页面正常但接口全失败，优先查 Vite 代理、网关与 Cookie/Secure 配置。
- 本地演示登录与 Swagger 的 token 用法不同；调试前端问题以 Network 面板里的 Cookie/状态码为准。
- 不要在前端硬编码大 ID 为 Number；不要新增依赖/UI 库（除非明确需要）；不要动后端契约来"迁就"页面。
- `Admin.vue` 只覆盖部分管理能力；没有页面不等于没有后端接口，先查 Swagger。

---

### S8 工程化与可观测：让结果可重复、可证明（3–5 天）

**目标**：能独立构建/测试/启动整套系统；能说清 CI 做了什么；能跑压测、故障演练与评测，并用证据说话。

**先修**：S0/S4/S5；Maven 与 Docker 基础。

**学什么**

1. **多模块与构建**：根 `pom.xml` 统一版本矩阵（Boot 4.2.0 / Cloud 2026.0.0 / AI 2.1.0 / ShardingSphere 5.5.3 / 其他）；`ticket-framework`、`ticket-api` 业务服务先 `mvn install`；`integration` profile 引入 `ticket-integration`。版本漂移由 `tools/ci/verify-matrix.ps1` 检查。
2. **两层测试**：`mvn test` 的单元测试（含 RAG 评测基线）；`mvn -Pintegration verify` 的容器集成测试（下单、支付、退款、Redis Lua、并发、追踪，`ticket-integration` 用 Testcontainers 起整套栈）。CI 另跑版本矩阵与密钥泄露检查。
3. **本地/容器启动**：`docker-compose.yml`、`Dockerfile`、`start-local.ps1`/`build-and-run.ps1`、`.env.example`；Nacos 默认配置在 `docker/nacos/config/`，`tools/nacos/seed-config.ps1` 发布。
4. **可观测**：Micrometer 指标（订单创建/库存扣减/释放、AI 调用、限流命中、对账 finding 等）；Actuator health/metrics；W3C traceparent/OTel 导出到 Jaeger（`tracing` profile）；`ticket-admin-service` 聚合健康/指标/历史/告警，支持 webhook。看 `docs/performance.md` 的指标定义、`docs/chaos.md` 的断言、`docs/ai-eval.md` 的评测。
5. **安全**：`check-secrets.ps1` 扫描已跟踪文件中的密钥/私钥/`sk-` 等；`docker/.env` 被忽略；服务身份密钥目录不进仓库；历史曾泄露并轮换（不要复用旧值）；生产应使用 Vault/KMS、最小权限 DB 账号、关闭 root 直连。
6. **文档与决策**：ADRs 记录版本矩阵与 Nacos 客户端选择；`docs/` 覆盖架构、部署、性能、故障、AI 评测；`tools/README.md` 说明脚本边界。文档与代码同步维护；改代码时顺手更新对应文档是加分项。

**按顺序读**

- 根 `pom.xml`；`.github/workflows/ci.yml`；
- `docs/deployment.md` 的 §1–§8（§9 是历史归档说明）；`docs/local-start.md`；`docs/performance.md`（方法与结论）；`docs/chaos.md`（矩阵、断言、限制）；`docs/ai-eval.md`；
- `docker/docker-compose.yml`、`docker/.env.example`、`docker/start-local.ps1`、`docker/build-and-run.ps1`、`docker/nacos/config/*`；
- `tools/README.md`、`tools/loadtest/LoadTest.java`、`tools/chaos/*`、`tools/ci/*`、`tools/nacos/seed-config.ps1`；
- `ticket-integration` 的 `TicketStack.java` 与 `*IT.java`；`ticket-admin-service` 的 `MonitorServiceImpl`、`AlertStateMachine`；
- `docs/adr/0001-version-matrix.md`、`docs/adr/0002-nacos-config-center.md`。

**动手 / 验收**

- 根目录 `mvn -B -ntp test`；能指出测试分布与任一失败报告位置。
- 若环境允许，`mvn -B -ntp -Pintegration verify`；解释它如何起容器、如何断言库存/支付/追踪（读 `CommerceIT`/`TicketStack`）。
- 跑 `.\tools\ci\verify-matrix.ps1`、`.\tools\ci\check-secrets.ps1`；能解释每个脚本检查什么。
- 按 `docs/performance.md` 跑一次读压测；按 `docs/chaos.md` 做一次 Redis/重复回调演练并跑断言；按 `docs/ai-eval.md` 跑一次 RAG 评测。
- 打开 `/actuator/health`、`/actuator/metrics`、Eureka、监控中心；若启用 tracing，在 Jaeger 里按 traceId 找到一条下单链路。
- 验收问题：CI 两个 job 各做什么？为什么要先 `mvn install`？压测的成功判定是什么？故障演练如何避免历史脏数据误报？密钥检查能发现什么、不能发现什么？指标 label 为什么要控制基数？
- **证据清单**（留下 5 份，用于复盘/面试）：时序图、并发/集成测试输出、压测 JSON/摘要、故障演练断言结果、RAG 评测结果。

**注意**

- 集成/容量测试需要 Docker 与较大内存，耗时较长；不要与本地 9 个服务进程同时抢资源。
- `CapacityIT` 需显式开启；故障脚本只对本地/测试环境，执行前确认容器名与数据卷，执行后确认组件已恢复。
- 不要把"能启动"当"通过"；不要把"某次压测结果"当"当前代码保证"；改动后复现同一口径。
- 文档中的数字与日期对应当时的环境和实现；复现以脚本和当前代码为准。新增功能后同步补测试、文档与证据。

---

<a id="s5"></a>

## 5. 从零复刻施工顺序（M0–M9）

先选路线：

- **路线 A（按仓库结构复刻）**：已有 Spring Cloud 经验，直接建多模块 + Eureka/网关/各服务；好处是毕业即接近仓库形态，难在早期环境与联调成本高。
- **路线 B（先最小闭环，再拆，推荐第一次从零做）**：先在一个 Spring Boot 应用里按包隔离 user/program/trade/pay，只依赖 MySQL + Redis，做同步下单和 Mock 支付；跑通后再拆出程序/支付/AI 等必要边界、加网关、分片。每一步都能映射回仓库的类，区别只是部署边界。**交易正确性不依赖微服务数量**，先把它练对；当前仓库也只保留“交易核心 + 库存/支付/用户/AI/运维”这几个必要边界。

下表按"能力递进"给出里程碑。每个里程碑结束都必须能运行/测试；不要并行打开多个中间件。

| 里程碑 | 最小交付 | 必须通过 | 仓库参照 |
|---|---|---|---|
| **M0 骨架与契约** | root 多模块或单应用分包；统一 Result/ResultCode/异常；日志 traceId；测试可运行；建 user/program/trade/pay 基础表（交易核心可先单库） | 错误响应统一；`mvn test` 可跑 | `common-core`、`common-web`、`sql/01`~`sql/04` |
| **M1 用户与节目** | 注册/登录/会话；购票人；节目/场次/票档/座位 CRUD 与公开查询；种子数据 | 注册→登录→浏览→加购票人；密码加密与失败锁定；基本校验 | `user-service`、`program-service`、`sql/01`、`sql/03` |
| **M2 订单 + 库存（同步单库）** | `clientToken` 请求表幂等；库存条件更新 + 锁座 + 流水 + 预占记录；订单/明细/快照；状态机 CAS；超时关单、取消、读己之写 | 同 token 并发只一单；8 抢 3 恰 3 单；同座只一人；取消回补；过期不能支付 | `OrderServiceImpl`、`OrderCreationService`、`StockDbService`、`OrderStateMachine` |
| **M3 支付与退款** | `P/R+订单号` 幂等单；Mock 渠道与回调；通知表与重试；整单退款、先查后退、定时重试；库存 CONFIRM/RELEASE | 重复回调只生效一次；取消后支付自动退款；重复退款只一张；退款释放库存 | `PaymentServiceImpl`、`RefundServiceImpl`、`PayOrderNotificationService`、`OrderStockTaskJob` |
| **M4 拆分与网关** | 拆服务 + Feign + Eureka；网关路由、Cookie/Bearer、白名单、会话、traceId；服务身份令牌；迁 Nacos 可选 | 经网关登录/下单；401/403 正确；直连 `/internal/**` 被拒；traceId 贯通 | `ticket-gateway`、`ticket-api`、`common-security`、`common-web` |
| **M5 请求状态机与补偿** | 请求表幂等 + 远程预占失败补偿（COMPENSATING/FAILED）；持久库存任务；支付通知重试；正向/反向对账 | 停 program 时下单失败可补偿/释放；超时/取消可回补；对账 finding 正确；无 Kafka/旧交易 Outbox | `OrderCreationService`、`OrderPersistenceService`、`OrderTimeoutApplicationService`、`OrderStockTaskJob`、`Reconcile*`、`ReverseStockReconcileJob` |
| **M6 读优化与治理** | 缓存 L1/L2 + 三防 + Pub/Sub；ES 或先只做 DB 搜索后再加；限流；Nacos；最后分片（先 single-db 对比） | 缓存失效/降级实验；ES 停用降级；429；订单路由可手算；集成测试通过 | `ProgramQueryServiceImpl`、`ProgramCacheRepositoryImpl`、`ElasticsearchProgramSearchRepository`、`CompositeModShardingAlgorithm` |
| **M7 AI Agent** | ChatClient 同步/流式；无 Key 降级；工具调用 + 审计；RAG（关键词→向量→混合/RRF）；会话与 trace；MCP 可选 | 无 Key 可用；工具只操作当前用户；检索调试接口可解释；评测下限通过 | `ChatServiceImpl`、`TicketTools`、`HybridRetriever`、`RagBaselineEvalTest` |
| **M8 前端与工程化** | 登录、节目/选座下单、订单/支付、AI SSE、管理/监控入口；Docker/启动脚本；CI；压测/故障/评测脚本 | 浏览器主流程可用；`npm run build`；CI 通过；能复现一次压测与断言 | `frontend/src`、`docker/`、`.github/workflows/ci.yml`、`tools/` |
| **M9 复盘与证明** | 画图、写 3 分钟讲解、整理证据、补测试/文档；找一处未覆盖边界提改进 | 能回答 §7 的 32 问；能展示 5 份证据 | 本文 §7–§9 |

**施工纪律**

1. **每步只开一个"新依赖"**：先把 MySQL/Redis 同步链路做对，再加 ES/Nacos，最后分片；不要把 Kafka/Outbox 作为默认下一步（本项目已证明移除它们后一致性更简单，见 ADR-0003）。
2. **先写失败用例**：幂等、并发、重复回调、超时，先写能暴露问题的测试，再实现/验证机制。
3. **不要跳过本地事务边界**：先实现单库同步版本，再引入 program/pay 远程调用与补偿，你才会真正理解哪些机制是必需的、哪些只是历史包袱。
4. **不要只照抄文档结论**：文档给的是设计意图，具体机制、字段与失败路径以当前代码、SQL 与测试为准。
5. **每个里程碑留证据**：测试输出、SQL 截图、接口响应、指标/日志、图。没有证据的设计说明只是"我觉得"。

<a id="s6"></a>

## 6. 源码地图：按阅读顺序查文件

下表是"读什么、为什么读"的快速索引；阶段内已经说过顺序，这里供复习和定位。路径为仓库相对路径，`★` 为必读。

| 顺序 | 文件 | 看什么 |
|---|---|---|
| 1 | `README.md` | 当前能力、端口、快速开始、目录 |
| 2 | `docs/architecture/01-architecture-design.md` | 总体原则、模块、分层、分片、鉴权、下单/库存/支付与缓存设计 |
| 3 | `docs/architecture/02-service-spec.md` | 服务契约与接口；按服务查阅，具体以当前代码为准 |
| 4 | `docs/architecture/03-seat-selection.md` | 当前库存/座位权威与事务（重要） |
| 5 | `docs/architecture/04-elasticsearch-search.md` | ES 索引、同步、降级 |
| 6 | `sql/02_ticket_program.sql`、`sql/03_ticket_trade.sql`、`sql/04_ticket_pay.sql` | 表结构、唯一键、分片库表、注释里的设计意图 |
| 7 | ★ `ticket-framework/ticket-common-core/src/main/java/com/ticket/common/core/api/Result.java` 与 `ResultCode.java` | 统一响应与错误码分段 |
| 8 | ★ `ticket-framework/ticket-common-web/src/main/java/com/ticket/common/web/handler/GlobalExceptionHandler.java` | 异常到错误码/HTTP 的映射 |
| 9 | ★ `ticket-framework/ticket-common-web/src/main/java/com/ticket/common/web/filter/TicketRequestContextFilter.java` | 验证网关令牌、恢复 `UserContext` |
| 10 | ★ `ticket-framework/ticket-common-security/src/main/java/com/ticket/common/security/jwt/JwtTokenProvider.java` 与 `LoginSessions.java` | 用户 JWT、会话键设计 |
| 11 | `ticket-framework/ticket-common-security/src/main/java/com/ticket/common/security/identity/ServiceIdentity.java` | 网关短期令牌、服务令牌、RSA 校验 |
| 12 | `ticket-framework/ticket-common-redis/src/main/java/com/ticket/common/redis/lock/RedisLock.java` | SET NX PX、Lua 释放、续期 |
| 13 | ★ `ticket-framework/ticket-common-sharding/src/main/java/com/ticket/common/sharding/algorithm/CompositeModShardingAlgorithm.java` | 分片基因/库表路由 |
| 14 | ★ `ticket-services/ticket-gateway/src/main/java/com/ticket/gateway/filter/JwtAuthGlobalFilter.java` | 白名单、Cookie/Bearer、Redis 会话、剥离伪造头 |
| 15 | ★ `ticket-services/ticket-user-service/src/main/java/com/ticket/user/application/UserAuthServiceImpl.java` | 注册、验证码、登录失败锁定、会话创建 |
| 16 | ★ `ticket-services/ticket-program-service/src/main/java/com/ticket/program/application/ProgramQueryServiceImpl.java` | 详情/票档读管线：布隆、空值、L1/L2、单飞 |
| 17 | ★ `ticket-services/ticket-program-service/src/main/java/com/ticket/program/application/StockDbService.java` | 库存权威：预占锁、条件更新、座位、流水、释放/确认 |
| 18 | ★ `ticket-services/ticket-program-service/src/main/java/com/ticket/program/infrastructure/cache/ProgramCacheRepositoryImpl.java` | 多级缓存、TTL 抖动、Pub/Sub 失效 |
| 19 | `ticket-services/ticket-program-service/src/main/java/com/ticket/program/infrastructure/search/ElasticsearchProgramSearchRepository.java` | 查询构造、索引、ES 客户端 |
| 20 | ★ `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/OrderServiceImpl.java` | 下单入口、归属/金额/过期校验、状态流转、创建支付 |
| 21 | ★ `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/OrderCreationService.java` | clientToken 幂等、请求状态机、租约、读己之写、补偿重试 |
| 22 | ★ `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/OrderReservationService.java` | 购票人归属、远程预占、订单快照 |
| 23 | ★ `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/OrderPersistenceService.java` | completeLocal/cancel/markPaid/markRefunded 的本地事务边界与库存任务 |
| 24 | ★ `ticket-services/ticket-trade-service/src/main/java/com/ticket/ticket/application/TicketIssuanceService.java` 与 `TicketRefundService.java` | 支付成功本地事务出票与幂等；票级退款编排（本地台账/额度 + 远程 pay/program 重试） |
| 25 | `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/OrderTimeoutApplicationService.java` | 双路到期扫描 + CAS 取消 |
| 26 | `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/job/OrderStockTaskJob.java` | 持久库存任务的领取与重试 |
| 27 | `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/application/job/ReverseStockReconcileJob.java` | 反向丢单扫描、失败请求释放、ORPHAN_DEDUCT |
| 28 | `ticket-services/ticket-trade-service/src/main/java/com/ticket/order/domain/reconcile/ReconcileClassifier.java` | 6 类 finding 的判定逻辑 |
| 29 | ★ `ticket-services/ticket-pay-service/src/main/java/com/ticket/pay/application/PaymentServiceImpl.java` | P+订单号幂等、渠道抽象、支付前校验 |
| 30 | ★ `ticket-services/ticket-pay-service/src/main/java/com/ticket/pay/application/PaymentCallbackServiceImpl.java` | 回调验签/金额、支付 CAS、落通知 |
| 31 | ★ `ticket-services/ticket-pay-service/src/main/java/com/ticket/pay/application/RefundServiceImpl.java` | 票级部分退款/旧整单退款、先查后退、重试、claim |
| 32 | ★ `ticket-services/ticket-pay-service/src/main/java/com/ticket/pay/application/PayOrderNotificationService.java` | 通知重试、取消后支付自动退款 |
| 33 | ★ `ticket-services/ticket-agent-service/src/main/java/com/ticket/agent/application/ChatServiceImpl.java` | AI 编排：会话、无 Key、工具、RAG、引用、trace、降级 |
| 34 | ★ `ticket-services/ticket-agent-service/src/main/java/com/ticket/agent/infrastructure/tool/TicketTools.java` | 5 个工具、用户匹配、下单幂等、审计 |
| 35 | ★ `ticket-services/ticket-agent-service/src/main/java/com/ticket/agent/infrastructure/rag/HybridRetriever.java` | 双路召回、RRF、重排、降级 |
| 36 | `ticket-services/ticket-agent-service/src/main/java/com/ticket/agent/infrastructure/mcp/McpToolCatalog.java` | MCP 懒加载、冷却、降级 |
| 37 | ★ `ticket-integration/src/test/java/com/ticket/integration/ConcurrencyIT.java` | 并发库存/座位、过期支付、限流预算的可执行验收 |
| 38 | `ticket-services/ticket-agent-service/src/test/java/com/ticket/agent/application/eval/RagBaselineEvalTest.java` | 离线 RAG 评测、回归下限 |
| 39 | ★ `tools/chaos/check-consistency.sql` | A1–A4 一致性断言（分片/单库；A5 发件箱断言已随 Kafka 移除） |
| 40 | `tools/loadtest/LoadTest.java` | 压测场景、成功率与延迟口径 |
| 41 | ★ `frontend/src/api/http.js` | Cookie、统一响应、401、雪花 ID 转字符串 |
| 42 | `frontend/src/views/ProgramDetail.vue` | 场次/票档/座位/购票人/下单/pending 轮询 |
| 43 | `frontend/src/views/AiChat.vue` + `frontend/src/api/agent.js` | SSE 解析、模型切换、MCP 状态 |
| 44 | `.github/workflows/ci.yml` | CI 两个 job 的实际命令与条件 |
| 45 | `tools/README.md`、`docs/performance.md`、`docs/chaos.md`、`docs/ai-eval.md` | 压测/演练/评测方法与证据 |

> 阅读顺序不是"1 到 45 必须一次读完"：先把 1、3、6、7–9、14、20–22、29–32 读透，其他按阶段取用。每次只带一个问题去读（如"释放为什么幂等？"），读完能回答就停。

<a id="s7"></a>

## 7. 自测题：32 问检验是否真懂

> 先合上文档口述，再看答案。答不出的题回到对应章节与代码；能答出 28 题以上，基本具备改造/面试讲解能力。

**身份与网关**

1. **网关校验完 JWT 为什么还要查 Redis 会话？**
   因为 JWT 签发后本身不可撤销；Redis 里保存会话代号（generation）与 session key（`jti`），登出/改密/禁用可让旧 token 立即失效。网关用 Lua 原子比较；Redis 不可用时校验失败返回 503，而不是放行。
2. **网关如何让下游信任用户身份？为什么不透传 `X-User-Id` 了事？**
   网关先剥离外部传入的用户头/令牌头，再用 RSA 私钥签发绑定目标服务、方法、路径、用户的短期 `X-Ticket-Gateway-Token`；下游验签后写 `UserContext`。如果直接信任 `X-User-Id`，任何能访问服务的调用方都能伪造身份。
3. **网关令牌和服务令牌有什么区别？**
   网关令牌由网关签发，携带用户身份，约 15 秒有效、绑定单次请求的目标/方法/路径；服务令牌由调用方服务签发，带 audience、约 60 秒有效，仅用于 Feign 调 `/internal/**`，不携带用户身份。两套验证分别防"伪造用户"和"伪造服务"。
4. **前端登录态是什么？Swagger 调试为什么不一样？**
   前端走 `browser-login`，JWT 放在 HttpOnly Cookie（`path=/api`、`SameSite=Lax`）；网关同时接受 Bearer/`token` 头供 Swagger/脚本调试。`logout` 撤销当前会话，同账号其他会话仍可能有效。
5. **`/api/order/orders` 未登录、普通用户访问监控、超限、Redis 故障分别是什么响应？**
   分别对应 401、403、429（带 `Retry-After`）、503（会话校验失败）；白名单与校验顺序在 `JwtAuthGlobalFilter`，限流在 `RateLimitGlobalFilter`。读过滤器的 `reject` 分支即可核对。

**交易与库存**

6. **库存权威在 MySQL 还是 Redis？为什么？**
   当前在 MySQL：`StockDbService` 在事务里做条件更新/座位锁定/库存流水/预占记录；Redis 只用于视图缓存、延迟队列、锁、会话、限流。数据库事务 + 条件更新能提供原子性与可用流水审计；Redis 缓存无法同时保证"写成功"与"可恢复/可审计"。这是当前实现，不是"缓存加速的 DB 写"。
7. **同一 `clientToken` 并发提交两次、或改了参数复用 token、或上次已失败，会怎样？**
   唯一键 `(user_id, client_token)` 保证只落一条请求；并发重复插入捕获后重读。参数指纹不同 → 40900；同一参数 → 复用/重放同一订单结果；`FAILED` 是粘性终态，返回原失败码，换新 token 才能重新下单。
8. **防超卖靠的是哪几层？**
   同一订单的预占/释放由 `d_stock_reservation` 行锁串行化；余票用 `UPDATE ... SET remain_stock = remain_stock - ? WHERE remain_stock >= ?` 的行锁条件更新；座位由唯一约束/行锁保护；`d_stock_log` 的 `(order_number, type)` 唯一键阻止重复扣/释；释放只认已存在的扣减流水；`markReleased` 阻止订单释放后的迟到扣减；这些都在数据库事务里完成。
9. **请求表、库存任务各存什么？为什么还需要它们？**
   `d_order_request` 存"用户想下什么单/推进到哪"（幂等 + 远程预占失败补偿）；`d_order_stock_task` 存"订单状态变了，需要通知节目服务 CONFIRM/RELEASE"（跨服务副作用重试）；`d_ticket_refund`/`d_ticket_change` 存票务售后的远程步骤重试；支付侧 `d_pay_order_notification` 解决支付→订单的同步。订单与票务已本地事务化，所以不再需要 `d_order_event`/Outbox。
10. **旧 Kafka/Outbox 为什么被移除？原来它们解决的问题现在靠什么？通知中心为什么又使用 Outbox？**
    Kafka 的两个主题只桥接项目内部的“异步落单”和“支付成功出票”；order 与 ticket 合并后，订单落库、已支付、出票、退款台账都在交易核心本地事务内完成，消息队列不再有真实消费方。原 Outbox 的可靠性目标改由“请求状态机 + 持久任务 + 重试 + 对账”承担；ADR-0003 记录了该决策与触发再拆分的条件。
11. **同一条支付通知/同一个持久任务被重复执行、或一直失败怎么办？**
    通知表/任务表按业务键唯一 + CAS/claim 租约领取；重复执行时订单按状态机合法跳转与业务键幂等（如出票按订单号唯一、库存按 `orderNumber/type` 或 `operationId` 幂等），不会重复出票/扣库存；失败保留重试时间与错误信息，由定时任务继续重试，超过窗口由对账/告警发现。
12. **订单超时怎么关？如果 Redis 整个挂了？**
    每 10 秒同时查数据库到期订单和 Redis 延迟 ZSet，去重后按订单 CAS `cancelExpired`；成功后写持久化 RELEASE 任务，由 `OrderStockTaskJob` 调节目服务释放。Redis 挂了延迟队列读取失败会降级为数据库扫描，仍能关单。
13. **为什么支付单号/退款单号用 `P/R + 订单号`，而不是随机号？**
    确定性单号让"重复创建支付/重复退款"天然落到同一条记录，唯一索引即幂等；P/R 前缀不参与分片基因，订单/支付/退款同分片；也不需额外幂等表。渠道侧同样用固定退款号做到"先查后退"。
14. **支付回调成功后，订单为什么不一定立刻已支付？通知表解决什么？**
    支付服务的回调事务只负责支付单与落通知；更新订单是跨服务调用，可能失败/超时。`d_pay_order_notification` 持久化"要通知订单什么"（PAID/REFUNDED），定时任务 claim 重试直到订单确认；避免回调成功但订单长期未支付、或重复回调重复改状态。
15. **订单已取消，又收到支付成功回调，怎么处理？**
    支付服务通知交易核心 `markPaid` 时因订单状态非法/已过期失败（`ORDER_STATUS_INVALID`）；`PayOrderNotificationService` 在确认通知前先持久化旧整单退款申请，后续走退款、通知链路；订单保持已取消，库存已由取消时的 RELEASE 任务释放，退款不会重复释放。
16. **退款为什么要"先查后退"？渠道超时/失败怎么办？**
    渠道可能在超时前已经退款成功；固定退款号 + 先 `queryRefund` 可以恢复"结果未知"的状态，只有查询为不存在才发起退款；PENDING 留给下次重试；成功才确认退款单/支付单并通知订单。定时任务扫描处理中的退款单。
17. **现在能否部分退款、收手续费、多次退款？**
    支持按票部分退款与一单多次退款：交易核心按 `refundRequestNo` 发起，支付侧按退款请求号幂等、按订单累计“处理中+成功”金额不超过实付；退票手续费由交易核心按开演时间阶梯计算（≥7 天 0%、48 小时至 7 天 10%、不足 48 小时 30%，开演前 2 小时截止）。旧整单全额退款（`R+订单号`、一单一次）仅 ADMIN 用于无票历史订单；已出票订单必须走票级退票流程。
18. **对账为什么只报告、不自动改数？UNKNOWN 为什么不能当通过？**
    自动按某一方改数可能把"部分正确"改成"整体错误"，且会掩盖根因；当前策略是落 `d_reconcile_record` + 告警，交给有上下文的修复流程（少量有把握的反向释放除外）。UNKNOWN 表示依赖失败/数据不足、无法下结论，不等于无问题；把它当通过会漏掉真实不一致。
19. **A1–A4 分别验证什么？为什么断言有缓冲窗口？**
    A1/A1B 超卖（累计/净扣减超过总库存）、A1C 余量越界、A2/A2B 订单与支付单状态不一致、A3 有扣减无订单且无释放（丢单/泄漏）、A4 已取消/已退款缺释放。窗口用于覆盖在途远程库存补偿、通知重试、退款补偿的短暂不一致，避免把"还在路上"误报为违规；原 A5（发件箱判死未释放）已随 Kafka/Outbox 移除。

**读优化与配置**

20. **缓存三防（穿透/击穿/雪崩）分别怎么实现？**
    穿透：布隆过滤器 + 空值缓存（60 秒）——不存在 ID 不反复打库；击穿：`LocalKeyLocks` 本地单飞 + 二次检查——热点失效只回源一次（JVM 内）；雪崩：详情 TTL 加随机抖动 + L1/L2 分层。再加写后删除与 Pub/Sub 通知各实例清 L1。
21. **多实例的 L1 缓存怎么保持一致？有什么已知窗口？**
    管理端写库后删除 L1/L2 并发布 `ticket:cache:evict` 消息，其他实例收到后清本机 L1；广播失败由 TTL 兜底。已知窗口：删除发生在事务提交前，且并发读可能在提交前把旧值重新读回；单飞只在单 JVM 内；因此是最终一致，不是强一致，要能说出 TTL/重建等兜底。
22. **ES 挂了怎么办？恢复后数据不一致怎么办？**
    `enabled=false` 或查询异常时 `ProgramSearchServiceImpl` 返回空，查询服务回落 MySQL LIKE；启动会建索引/重建（`reindex-on-startup`），写操作同步单条失败仅记日志；可用 `/api/program/admin/es/reindex`、`/status` 重建/检查。写同步失败会造成短时不一致，由重建修复。
23. **Nacos 启动时不可用和运行期不可用分别怎样？**
    所有 import 带 `optional:`，启动时不可用就用本地 yml；但此时不注册监听，Nacos 恢复后**需要重启**才能监听变更。运行期依赖监听刷新配置；密钥类配置仍走环境变量，不放 Nacos。细节见 ADR-0002。

**分库分表与一致性**

24. **订单号里的分片基因怎么算？为什么支付/退款与订单同分片？**
    订单号末 4 位 = `userId % 10000`；订单表 = 基因 % 4，库 = (基因 / 4) % 2；支付单/退款单表 = 基因 % 2，库 = (基因 / 2) % 2；`P`/`R` 前缀忽略，所以同订单三张单据基因相同、落同库同表组。
25. **只靠每张物理表的唯一索引，为什么能保证全局唯一？**
    同一业务键（订单号、`client_token`、`out_order_no`）具有相同分片基因，必定路由到同一张物理表；单表唯一约束等价于该业务键的全局唯一。`client_token` 查询要带 `user_id`（分片列）。
26. **哪些查询会广播到所有分片？为什么允许？**
    没有分片键的定时/运维/后台查询，例如 `findDue`、`findExpired`、对账窗口扫描、通知扫描；它们不在在线热路径，通常有 LIMIT/批量、异步执行，且总量可控。若成为瓶颈，再考虑加分片键、索引表或离线汇总。
27. **没有 XA，跨服务怎么保证最终一致？**
    交易核心内的订单、票务额度/出票/退款台账用本地事务（订单分片表 + `!SINGLE` 票务单表在同一数据源）；只剩 program 库存与 pay 支付两个远程边界，通过请求状态机、持久任务（库存 CONFIRM/RELEASE、退款/改签重试）、支付通知表（至少一次重试）、幂等与正反向对账收敛；牺牲强一致换可用性与可恢复性，并明确失败窗口与补偿。

**AI、前端与验证**

28. **没有配置 AI Key 时，三个助手分别会怎样？**
    模型注册表没有可用模型；规则助手仍可走混合检索并返回命中原文+引用；贴心/运维助手返回"AI 模型未配置：请设置环境变量 AI_API_KEY 后重试。"之类的提示；服务正常启动，不抛 500。`/api/agent/models` 可看状态。
29. **RAG 的召回/融合/重排流程是什么？默认 embedding 有什么局限？**
    知识文档切块入内存向量库；向量召回（或本地哈希向量）+ 关键词 BM25 召回 → RRF 融合（k=60）→ 按覆盖率 0.45/标题 0.15/向量 0.40 重排；纯关键词是降级路径；引用去重后附加来源。默认本地哈希 512 维是确定性的，但无语义泛化；生产应换真实 embedding 并用同题重跑。
30. **MCP 不可用时运维助手为什么还能回答？**
    MCP 工具目录懒加载、失败冷却约 30 秒并返回空；运维助手同时挂了本地 `OpsTools`，不可用时退到本地 actuator/Eureka 查询；`/api/agent/observability/mcp` 记录连接/最近错误。没有 agent-service 不是整个运维能力不可用。
31. **历史 41 题 RAG 评测的 Recall@3=1.0000（本地哈希）、k=1 Recall=0.9756 能说明什么、不能说明什么？**
    说明在固定 41 题/2 篇文档/103 片段、固定检索参数与本机哈希 embedding 下，top-3 召回全部期望证据项（k=1 有 2 题未满分），回归下限能拦住改坏；它不代表当前冻结 100 题/真实 embedding 的指标，也不能证明生成答案无幻觉，当前主口径见 `docs/ai-eval.md`。
32. **前端为什么要处理 19 位 ID？如何证明"没有超卖"而不是只报 QPS？**
    JS Number 超过 `2^53-1` 会丢精度；`http.js` 在 `JSON.parse` 前把超安全范围的整数字面量转成字符串，页面统一按字符串比较/传参。证明不超卖要靠并发/容量测试与数据断言：逐笔核对订单、扣减/释放流水、余票、座位、电子票与支付单（A1–A4 断言与对账 finding），并复跑同一口径；QPS 只说明吞吐，不说明正确性。

<a id="s8"></a>

## 8. 实现约定与踩坑清单

### 8.1 容易误解的实现事实（核对表）

| 容易误解的点 | 当前实现 | 以哪里为准 |
|---|---|---|
| 库存权威 | MySQL 事务内条件更新 + 预占行锁 + 库存流水（`StockDbService`）；Redis 做座位/余票视图、延迟队列、锁、会话、限流 | `03-seat-selection.md`、`StockDbService`、`d_stock_log` |
| 网关如何传身份 | 网关剥离外部用户头，签发短期 `X-Ticket-Gateway-Token`；下游 `TicketRequestContextFilter` 验签恢复用户；内部 Feign 用 `X-Service-Token` | `JwtAuthGlobalFilter`、`ServiceIdentity`、`TicketRequestContextFilter` |
| 会话 Redis key | generation + 按 sessionId 的 session key，`jti` 与会话绑定 | `common-security/.../LoginSessions.java`、`RedisLoginSessionRepository` |
| 本地事务与补偿 | 交易核心本地事务完成准入/订单/出票/退款台账（`completeLocal`/`markPaid`/`TicketIssuanceService`）；远程 program 库存与 pay 支付通过请求状态机、持久 `d_order_stock_task`、通知与重试收敛；失败是粘性 `FAILED`，换新 token 重下；已无旧 Kafka/旧交易发件箱（通知 Outbox 独立） | `OrderCreationService`、`OrderPersistenceService`、`OrderStockTaskJob`、`TicketIssuanceService` |
| 支付能力 | 默认 Mock 渠道（local/test）与显式开启的支付宝沙箱渠道（page.pay/查单/退款/退款查询/回调验签/查单补偿）；本地回调是 `POST /api/pay/callback/mock`，支付宝回调是 `/api/pay/callback/alipay` | `PaymentServiceImpl`、`MockPaymentChannel`、`AlipayPaymentChannel`、`AlipayQueryCompensationJob`、`AlipayCallbackController` |
| 退款能力 | 票级部分退款按 `refundRequestNo` 幂等、支持一单多次、手续费阶梯；旧整单退款仅 ADMIN 无票订单（`R+订单号` 一单一次）；先查后退，处理中可重试，明确失败记为失败 | `TicketRefundService`、`RefundServiceImpl`、`RefundBillMapper` |
| 登录用法 | 浏览器走 `browser-login` 的 HttpOnly Cookie；网关同时接受 Bearer/`token` 头供 Swagger/脚本；旧 localStorage 字段会被清理 | `UserAuthController`、`JwtAuthGlobalFilter`、`http.js` |
| 开放 API / 渠道签名 | 网关有 `ChannelSignatureGlobalFilter` 与签名配置，但当前未找到 `/api/open/**` 的控制器与路由；它是已有安全组件 + 待补的开放接口 | 网关配置、`ChannelSignatureGlobalFilter`、`ticket_user.d_channel`（渠道配置） |
| SSE 协议 | `POST /api/agent/chat` 返回 `text/event-stream`：`message` 为增量文本、`done` 结束（带 `chatId`）；同步接口是 `/api/agent/chat/sync` | `AgentChatController`、`ChatServiceImpl`、`frontend/src/api/agent.js` |
| 源码注释 | 代码注释与 Swagger 注解已同步当前实现；后续修改仍可能出现滞后 | 以代码、DTO 与测试为准 |

**核对方法**：先跑对应测试/接口 → 再看类与 SQL → 最后才看文档结论。文档里的数字要能用仓库内脚本复现；不能复现的就标注"项目记录，未复现"。

### 8.2 版本与构建

- **版本矩阵必须整体对齐**：JDK 21 + Spring Boot 4.2.0 + Spring Cloud 2026.0.0 + Spring AI 2.1.0；不要单独升级某一个；兼容性校验器不要关；改版本先跑 `tools/ci/verify-matrix.ps1`。原因见 ADR-0001。
- **Nacos 不要换回 Spring Cloud Alibaba starter**：旧 SCA 版本编译依赖 Boot 3.2 已迁移/删除的包；当前用自研 `ticket-common-config` 接入 Boot 4.2 ConfigData。见 ADR-0002。
- **okio 固定在 3.18.1**：Boot BOM 默认版本与 MCP 的 okhttp 不匹配，运行期会 `NoSuchMethodError`（表现为 AI 聊天 500）；改动依赖前先看根 POM 注释与矩阵检查。
- **Boot 4 拆分了 RestClient starter**：`ticket-agent-service`/`ticket-admin-service` 需要相应 starter；缺了会在启动时报 `No qualifying bean of type RestClient$Builder`。
- **Jackson 有两套**：Boot 4 默认 `tools.jackson`，部分模块（尤其网关验签）仍用 `com.fasterxml.jackson`；改序列化相关代码时先确认模块用的是哪套，不要想当然 import。
- **先 `mvn install` 框架/API 模块**：本地按模块 `spring-boot:run` 时，`ticket-common-*`、`ticket-*-api` 必须先进入本地仓库；否则服务"全部未就绪"的根因常常是依赖解析失败。
- **测试命令要带 `-am`**（或先 install）：`-pl` 指定模块时，上游框架/API 未安装就加 `-am`；运行单个测试用 `-Dtest=...` 并视需要 `-Dsurefire.failIfNoSpecifiedTests=false`。
- **集成测试需要 Docker/Testcontainers**，CI 用 `-Pintegration verify`；容量测试默认跳过，需要 `-Dticket.benchmark=true`。不要在没有 Docker 的机器上把超时当成业务失败。

### 8.3 运行与环境

- **`docker/.env` 六个必填项**：`MYSQL_PASSWORD`、`JWT_SECRET`（≥32）、`DATA_KEY`（Base64 解码后 32 字节）、`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY`（后两者 ≥32 字符）、`RABBITMQ_PASSWORD`；格式不对服务会直接启动失败。PowerShell 手动设变量要用单引号，否则含字母的值会被当命令、纯数字会丢前导 0。
- **Docker 宿主机端口不同**：MySQL 13306、Redis 26379、ES 9200（默认）；容器内仍是标准端口。IDE/客户端连错端口是常见"连不上"原因。
- **内存**：本地 9 个 JVM + 中间件，建议 ≥8GB；同时跑集成测试/压测前先停掉不必要的进程。
- **可选组件按降级设计工作**：ES/Nacos 不启动时分别使用 MySQL 搜索、本地 yml；Nacos 降级时日志有 WARN，不代表失败。`PROGRAM_ES_ENABLED=false` 可用于本次启动的降级实验（设在同一终端再启动脚本）；Kafka 已移除，`ORDER_ASYNC_ENABLED` 等变量不再存在。
- **本地 HTTP 与 Cookie**：`BROWSER_ORIGINS` 要包含前端来源（如 `http://localhost:5173`），`SESSION_COOKIE_SECURE=false`；生产用 HTTPS + Secure。
- **日志与健康**：先看 `logs\<service>.log` 开头的 `[ERROR]`、`/actuator/health`、Eureka 注册；启动脚本会等待健康检查，别在未就绪时反复重启。
- **Nacos 配置语义**：所有 import 带 `optional:`；启动时 Nacos 不可用会退回本地 yml 且**不注册监听**，恢复后需要重启；本地联调可用 `NACOS_CONFIG_PREFERENCE=local` 强制优先本地；密钥仍走环境变量。
- **`docker/.env` 已在 `.gitignore`**；历史提交曾泄露密钥并已轮换，不要从旧 commit 复制。

### 8.4 故障语义（最容易说错的地方）

- **Redis 故障**：受保护接口的会话校验依赖 Redis，失败会返回 503（不是放行）；网关限流默认 **fail-open**；渠道验签在 Redis 不可用时是 **fail-closed**（503）；超时延迟队列的读取失败可降级到 DB 扫描；库存与订单的权威在 MySQL。不同路径策略不同，别笼统说"Redis 挂了系统就全挂/全放行"。
- **旧 Kafka/旧交易 Outbox 已移除**：下单落单/支付出票都在交易核心本地事务内；跨服务一致性只剩 program（库存预占/释放/确认）、pay（支付/退款）与通知/退款任务重试、对账。通知中心另有独立 RabbitMQ/通知 Outbox；不要再用“旧 Kafka 挂了会怎样”描述交易主链，通知的 MQ 故障见 ADR-0004。
- **ES 故障**：搜索降级 MySQL；启动重建/管理端 reindex 恢复；写索引失败仅日志，存在短时不一致窗口。大数据量时注意 `reindex-on-startup` 的启动开销。
- **Nacos 故障**：启动不可用 → 本地 yml、不监听；恢复需重启。运行期刷新依赖监听与 `@RefreshScope`/`@ConfigurationProperties`，不要假设任意 Bean 都热更新。
- **至少一次，不是精确一次**：通知、退款、改签、库存任务、对账修复都可能重复执行；幂等靠唯一键/状态 CAS/固定业务号，不靠“只投递一次”。
- **超时/失败的重试窗口**：不同表有 claim 租约（约 15–30 秒）、重试间隔、断言缓冲窗口（A2 60 秒、A3/A4 5–10 分钟）；不要用“立刻不一致”就判定失败，也不要把“缓冲期内没看到问题”当永远正确。

### 8.5 并发、缓存与分片

- **缓存失效在事务提交前**：可能出现短时脏缓存；靠 TTL、L1 1 分钟、Pub/Sub、重建等兜底；单飞只在 JVM 内；布隆不支持删除。不要把它们说成"强一致"。
- **库存的 `conditional-deduct-enabled` 默认关闭**：两条扣减路径都要读；不要为了"优化"随手切换。无论哪条路径，库存权威都在 DB。
- **分片迁移**：当前版库布局由 `sql/01`~`07` 初始化（`ticket_ticket` 单表并入 `ticket_order_0`、`ticket_base_data` 并入 `ticket_user`、`ticket_admin` 改名）；旧库按 `deployment.md` 的“已有部署更新”迁移或重建，`sql/migrations/` 仅作历史参考；`single-db` profile 只作对比/排障。
- **广播查询**：无分片键的 SQL 会广播；不要把它们放进高并发在线路径；对账/通知扫描保持批量和限流。
- **长事务/远程调用**：不要把 Feign/HTTP 包进数据库事务（当前 `StockDbService` 只处理本地事务，预占远程调用在订单侧事务外）；新功能先画清事务边界。
- **失败状态不可"自愈"**：`FAILED` 请求需要新 token；不要再手动把失败状态改回成功来“修复”，先弄懂额度/库存/支付是否已补偿。
- **A1–A4 与对账**：断言有误报缓冲窗口；历史数据可能已有违规；先记录基线，只认“恢复后新增”。A5 发件箱断言随 Kafka 移除。不要用“自动改数”掩盖问题。

### 8.6 AI、前端、测试与安全

- **AI Key**：只放环境变量/未跟踪的 `docker/.env`；空 Key/`dummy` 视为未配置；不要把 key 写入知识库、prompt、测试资源或 README。
- **Embedding 两套配置**：运行时用 `EMBEDDING_*`；`RagEmbeddingEvalTest` 用 `TICKET_AI_EMBEDDING_*`；本地哈希默认 512 维、无语义泛化；换真实 embedding 后用同一评测集重跑并更新基线。
- **向量库内存态**：`SimpleVectorStore` 重启即重建；生产化需要持久化/重建策略；不要承诺"重启后索引还在"。
- **工具与 MCP**：`createOrder` 工具有副作用，靠审计、用户归属、幂等 token 控制；MCP 懒加载、失败冷却、本地 OpsTools 降级；工具/提示内容可能来自不可信输入，注意 prompt 注入与 PII。
- **前端**：Cookie + `credentials: 'include'`；必须通过 Vite 代理或同源访问；HTTP 本地要关 Secure；19 位 ID 不能直接 `Number`；`pending` 需要轮询；`Admin`/AI 观测页面覆盖有限，以 Swagger 和实际接口为准。
- **测试边界**：压测/演练会真实扣库存、停容器，只在本地/测试环境；`CapacityIT` 需显式开关；Docker 要可用；运行单项测试加 `-Dtest`；不要在脏库上做"新增违规为 0"的结论。
- **安全**：`tools/ci/check-secrets.ps1` 能扫已知泄露值/`sk-`/私钥/字面密钥，但不能替代密钥管理；生产用 Vault/KMS、最小权限 DB 账号、关闭 root 直连、Mock 渠道仅本地/测试。
- **不要把文档当运行时保证**：最终以 Swagger、当前 Controller、SQL 与测试为准；发现不一致时顺手修文档或在 PR 说明。

---

<a id="s9"></a>

## 9. 学完之后：证明、表达与进阶

### 9.1 用 3 分钟讲清这个项目

建议按"难点 → 方案 → 证据 → 我的工作"讲：

1. **场景与难点（30 秒）**：演出票务的库存/座位是稀缺资源，最怕超卖、重复扣款、丢单；支付/消息/依赖都会失败。
2. **整体方案（40 秒）**：网关统一鉴权与身份；9 个部署单元中交易核心合并了订单与票务（准入/额度/订单/出票/退改/核销本地事务，原 12 服务中的 Kafka/旧发件箱已按 ADR-0003 移除），通知中心通过 RabbitMQ + 通知 Outbox 异步处理用户通知（ADR-0004）；program 库存与 pay 支付是远程边界，靠请求状态机、持久库存任务、支付通知、退款/改签重试与对账收敛；订单/支付按基因分片。
3. **关键取舍（40 秒）**：库存权威在 DB 而非缓存；幂等靠唯一键与请求表而非单靠 Redis；至少一次 + 幂等而非 exactly-once；对账只报告不自动改数；ES/Nacos/AI 都有明确降级。
4. **验证（40 秒）**：并发库存/座位测试、历史 409 笔下单零超卖实测（旧架构，需说明口径）、故障演练与 A1–A4 断言、当前 AI 评测口径（冻结 100/hard 40/AGENT 40）与历史 41 题回归下限。说清口径与限制。
5. **我的工作与不足（30 秒）**：你真正实现/复现/改动的部分；当前限制（如 program/pay 仍是远程边界、SimpleVectorStore 内存、缓存短时一致窗口、支付仅 Mock 渠道、收敛后 trade 发布影响面更大）。

### 9.2 留下的 5 份证据

1. 一张**下单主链路时序图**（请求表 → 本地准入 → 远程预占 → 本地落单 → 超时 → 支付/回调 → 本地出票/退款）。
2. **并发/集成测试输出**（同 token 并发、8 抢 3、座位竞争、重复回调、过期支付）。
3. **压测文件与摘要**（`tools/loadtest/result-*.json` 或自己跑的 JSON；写清配置与口径）。
4. **故障演练结果**（Redis 停止/重复回调前后，断言新增违规 0；诚实记录历史违规/基线；Kafka 场景已移除）。
5. **RAG 评测报告**（当前 `docs/ai-eval.md` 顶部口径：冻结 100/hard 40/146 校准/AGENT 40；历史 41 题单独标注；说明本地哈希/真实 embedding 的口径）。

### 9.3 写进简历/作品集的正确方式

只写你真正做过、能讲清、能复现的部分，不要把原项目 README 的数字直接据为己有。示例句式（按实际修改）：

- "基于 Spring Boot + MySQL + Redis 复现票务交易主链路：`clientToken` 请求幂等、条件更新扣减库存与座位、请求状态机与本地事务化、支付通知与票级/整单退款重试、对账兜底与分库分表路由；主导架构收敛（12 个部署单元合并为 8 个、移除旧 Kafka/旧发件箱），并新增通知中心（RabbitMQ + 通知 Outbox、重试/死信/管理端重放、SSE 未读与 Redis Pub/Sub 跨实例广播，见 ADR-0003/0004）。"
- "在本地复跑并发/容量测试，核对订单、库存流水、余票、电子票与支付单，验证无超卖；用故障演练与一致性断言验证依赖抖动后的恢复。"
- "实现/扩展了 XXX（例如新增一个 Agent 工具并补审计与测试），并把 RAG 离线评测接入回归基线。"
- "对某处过时说明/实现进行了修正，并补测试/ADR（写清问题、方案、验证）。"

> 如果不确定该说"实现"还是"复现/验证"：说后两者。诚实是工程能力的一部分，而且面试官会追问细节，能讲清失败窗口比背指标更有说服力。

### 9.4 五个进阶练习（按难度递增）

1. **扩展退改规则**：当前已支持票级部分退款、阶梯手续费与同节目跨场次/跨票档补差价改签；可在此基础上增加跨节目改签、候补转正或更细的阶梯规则，从金额校验、退款/改签任务模型、渠道契约、订单状态、对账到测试完整改一遍；先写失败场景（多次退款、渠道超时、并发）。这是把 S4 学透的最好方式。
2. **补齐开放 API 渠道验签**：仓库有 `ChannelSignatureGlobalFilter`、渠道表和公钥，但未发现 `/api/open/**` 路由/控制器；设计一个只读开放接口（或核对是否已在别处实现），补重放/时间窗/密钥轮换测试，注意失败关闭。
3. **给 AI 助手加一个工具**：例如按订单号查询（只读）或退款规则查询；必须限制用户归属、加审计、补 `TicketToolEvalTest` 风格的测试，并验证模型不可用时的行为。
4. **检索/裁判策略实验**：在现有多节点 ES kNN + Redis 快照降级 + 证据门槛/模型裁判基础上，比较不同 embedding/重排/裁判模型对当前冻结 100 题、hard 40 端到端与历史 41/44 题指标、延迟和成本的影响，并诚实更新评测结论。
5. **补齐可观测与压测**：给库存任务积压/重试、支付通知延迟、退款/改签重试、出票失败率、AI token/费用加指标与告警阈值；设计一个故障矩阵，用演练验证告警是否真能触发；同时对当前 8 单元架构重新跑一遍容量基线。
   （可选：多级缓存的跨实例一致性与延迟双删实验；用数据证明改进而不是"感觉更快"。）

### 9.5 下一步阅读

- Spring Boot / Spring Cloud / Spring AI 官方文档（以项目中用到的特性为线索：ConfigData、Gateway、Tool Calling、VectorStore）。
- ShardingSphere-JDBC 分片与绑定表；Redis Lua 原子性；MCP/Spring AI 工具与检索协议。
- 分布式系统模式：Transactional Outbox、Idempotent Consumer、Saga/补偿、CQRS（交易旧 Kafka/旧 Outbox 已移除，保留持久任务与幂等消费者思想；通知中心以 RabbitMQ + 通知 Outbox 实现至少一次投递 + 幂等消费，可对照 ADR-0003/0004 理解“何时该拆出去”）。
- 数据密集型应用系统设计（DDIA）中事务/复制/一致性部分；`Release It!` 关于故障模式与降级。
- 本项目 `docs/performance.md`、`docs/chaos.md`、`docs/ai-eval.md`：重点学"口径、限制、诚实声明"。

---

<a id="sa"></a>

## 附录 A：常用命令

> 以下均为仓库根目录（PowerShell）；首次先准备 `docker\.env`。命令只用于本地/测试环境。

```powershell
# 一键启动（本机 MySQL/Redis；会先 mvn install）
.\docker\start-local.ps1
.\docker\start-local.ps1 -SkipBuild        # 确认框架/API 模块没变时跳过安装
# Docker 全量启动（含中间件）
.\docker\build-and-run.ps1

# 前端
cd frontend
npm install
npm run dev
npm test
npm run build
cd ..

# 构建与单元测试
mvn -B -ntp -DskipTests install
mvn -B -ntp test

# 只跑 RAG 离线评测
mvn -B -ntp -pl ticket-services/ticket-agent-service -am test `
  "-Dtest=RagBaselineEvalTest" "-Dsurefire.failIfNoSpecifiedTests=false"

# 容器集成测试（需要 Docker）
mvn -B -ntp -Pintegration verify

# 容量测试（默认不跑）
mvn -B -ntp -Pintegration "-Dit.test=CapacityIT" "-Dticket.benchmark=true" verify

# 版本矩阵 / 密钥检查
.\tools\ci\verify-matrix.ps1
.\tools\ci\check-secrets.ps1

# 压测（读场景；下单需 token/购票人，见 tools/README.md）
java tools\loadtest\LoadTest.java --scenario read-programs --concurrency 50 --duration-seconds 60

# 故障演练（只对本地/测试环境；执行前看 docs/chaos.md）
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis
.\tools\chaos\assert-consistency.ps1
```

- 快速冒烟：`docs/smoke-test.ps1`、`docs/seat-smoke-test.ps1`、`docs/es-smoke-test.ps1`（依赖种子数据与完整基础设施；先读脚本）。
- 单独测试：`mvn -B -ntp -pl ticket-services/ticket-trade-service -am test "-Dtest=OrderReservationServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false"`。
- 离线仓库/本机 JDK 路径按 `docs/local-start.md` 与 `docs/ai-eval.md` 设置；命令失败先看第一条 ERROR 与退出码。

<a id="sb"></a>

## 附录 B：文档阅读顺序

**第一轮（S0–S2）**

1. `README.md`（快速开始、架构、功能、目录）
2. `docs/local-start.md`（启动、排错）
3. `docs/deployment.md` 的启动与冒烟部分
4. `docs/architecture/01-architecture-design.md`（总体设计、鉴权、库存、支付、分片、缓存）
5. `docs/architecture/02-service-spec.md` 的 §0、§1–§5（按服务查阅；接口细节以代码为准）
6. `docs/architecture/03-seat-selection.md`（全文）
7. `docs/architecture/04-elasticsearch-search.md`、`docs/adr/0001-version-matrix.md`、`docs/adr/0002-nacos-config-center.md`、`docs/adr/0003-service-consolidation.md`

**第二轮（S3–S5）**

8. `docs/performance.md`（压测方法、指标口径与各日期实测）
9. `docs/chaos.md`（演练矩阵、断言与实测记录）
10. `tools/README.md`；`docs/adr` 重读；`docs/deployment.md` 的分片/配置/故障演练部分
11. `docs/architecture/01-architecture-design.md` 与 `03-seat-selection.md` 的当前实现说明（对照代码验证）

**第三轮（S6–S8）**

12. `docs/ai-eval.md` 全文；`docs/deployment.md` 的 AI 部分
13. `frontend/README.md`、`docs/api-docs.md`、`tools/README.md`
14. 代码与测试（优先级高于文档）：§6 的地图 + 对应 `src/test`

**按问题查**

- 端口/启动/环境：`docs/local-start.md`、`docs/deployment.md`
- 接口与 Swagger：`docs/api-docs.md` + 当前 Controller
- 性能与容量：`docs/performance.md` + `tools/loadtest`
- 故障与断言：`docs/chaos.md` + `tools/chaos`
- AI 评测：`docs/ai-eval.md` + agent `src/test`
- 版本决策：`docs/adr/*`

<a id="sc"></a>

## 附录 C：术语表

| 术语 | 含义（在本项目中） |
|---|---|
| 节目 / 场次 / 票档 / 座位 | 演出（Program）；具体演出时间（ShowTime）；价格与库存档位（TicketCategory）；可售座位（Seat，按场次隔离） |
| 购票人 | 当前用户的实名购票信息（TicketUser）；下单时校验归属并快照到订单 |
| 预占 / 确认 / 释放 | 预占：下单扣余票并锁定座位；确认：支付后把锁定座位变已售；释放：取消/超时/退款回补余票并释放座位 |
| `clientToken` / 请求指纹 | 客户端幂等键；配合参数 SHA-256 指纹，保证同 token 同参数同结果、不同参数冲突 |
| 请求状态机 | `d_order_request`：`clientToken` 幂等 + 远程库存预占失败后的补偿推进（REQUESTED/CREATED/COMPENSATING/FAILED）；替代了原发件箱的请求期职责 |
| 发件箱 / DLT（历史） | 原 `d_order_event` 与 Kafka 死信机制已随 2026-12-19 架构收敛移除（ADR-0003）；保留“先持久化再处理”的思想在请求表、库存任务、通知表中 |
| 库存任务 | `d_order_stock_task`：订单状态变化后的 CONFIRM/RELEASE 待办，持久化重试 |
| 通知表 | `d_pay_order_notification`：支付→订单的 PAID/REFUNDED 待办，至少一次送达 |
| 对账 / finding | 对比订单、库存、支付数据发现不一致；finding 是记录下来的问题类型；`UNKNOWN` 表示无法下结论 |
| 分片基因 | 订单号末 4 位 = `userId % 10000`，决定库/表路由并保证同一业务键同分片 |
| CAS | Compare-And-Set：`UPDATE ... WHERE status = 期望值` 的条件更新，用于状态流转幂等 |
| 读己之写 / pending | 并发或落库尚未提交时返回 `pending=true`，客户端按订单号/状态接口轮询；交易核心本地事务落单后即可直接返回订单 |
| 缓存三防 | 穿透（布隆 + 空值）、击穿（本地单飞）、雪崩（TTL 抖动 + 多级缓存） |
| SSE | Server-Sent Events；本项目 AI 流式接口输出 `message`/`done` 事件，前端用 fetch 解析 |
| RAG / Embedding / RRF | 检索增强生成；把文本转向量；多路召回结果按排名倒数融合（k=60） |
| MCP | Model Context Protocol；本项目用运维助手调用 `ticket-agent-service` 的工具 |
| 降级 | 依赖不可用时退到可用路径（ES→MySQL、Nacos→本地 yml、AI 无 Key→检索原文、MCP→本地工具；旧 Kafka 已移除，通知中心使用 RabbitMQ） |
| ACK / claim / 租约 | 消息/任务的确认与领取机制；用到期时间防多实例重复处理 |

---

> 最后：这份指南的顺序是"先让系统能工作，再让它正确，再让它可证明，最后才让它更聪明"。任何阶段卡住时，回到三个问题：**失败窗口在哪？幂等键是什么？怎么验证？** 能回答这三个问题，比多读十几个类更有价值。
