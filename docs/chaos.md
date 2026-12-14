# Ticket-System 故障注入与一致性验证

> 12 月 9 日基线只含压测和一致性断言，对应当时的下单实现。12 月 12 日的新流程、容器和进程故障实测见文末。
> 本文第 1–5 节的预期行为已按当前代码校订（2026-12-14）：下单走 `d_order_request`、`d_order_event` 发件箱、
> `d_order_stock_task` 持久化任务，库存写权威在 MySQL；第 6 节与文末实测是历史版本记录，不能直接当作当前 HEAD 的复现结果。
>
> 本机现有历史测试数据中，A3（有扣减流水但订单不存在）和 A4（取消订单缺释放流水）已经存在违规行，
> 所以 `run-chaos.ps1` 默认先做"基线"，只把**恢复后比基线新增**的违规判为本次失败。正式演练建议在干净库上做。

## 1. 目的与边界

目标：验证项目在依赖抖动/重复请求下**不产生资金/库存不一致**，并留下可复核的断言证据。

- 允许：本地或测试环境停止 `ticket-redis` / `ticket-kafka` 容器；重复投递 Mock 支付回调。
- 禁止：生产环境；对真实支付渠道重复回调；手工改 Redis/DB 后不留记录。
- 不需要改 Java 源码/pom/yml/sql；演练只操作容器和 HTTP 接口。

## 2. 脚本清单

| 文件 | 作用 |
|---|---|
| `tools/chaos/redis-down.ps1` | 停止/启动/查看 `ticket-redis`，校验 Docker 与容器状态，打印预期影响 |
| `tools/chaos/kafka-down.ps1` | 停止/启动/查看 `ticket-kafka`，校验 KRaft 健康与 `order-create` topic |
| `tools/chaos/duplicate-pay-callback.ps1` | 对同一 `outOrderNo` 连续投递 N 次 Mock 回调，校验支付单/订单幂等 |
| `tools/chaos/check-consistency.sql` | 8 条一致性断言（A1/A1B/A1C/A2/A2B/A3/A4/A5），支持分片/单库两种布局，0 行 = 通过 |
| `tools/chaos/assert-consistency.ps1` | 从 SQL 抽取 CORE + OUTBOX 断言段执行，输出 PASS/FAIL；`-Layout auto/sharded/single` |
| `tools/chaos/run-chaos.ps1` | 编排：预检 → 基线 → 停组件 → 引导压测 → 恢复 → 断言 → PASS/FAIL 摘要 |

## 3. 故障注入矩阵

| # | 故障 | 注入方式 | 预期行为（代码依据） | 一致性断言 | 恢复步骤 |
|---|---|---|---|---|---|
| 1 | Redis 不可用 | `redis-down.ps1 -Action stop` | 已登录请求在网关会话校验阶段返回 503（`JwtAuthGlobalFilter`，不静默放行）；限流 Redis 异常默认 `fail-open`（`RateLimitGlobalFilter`）；渠道签名 `/api/open/**` 依赖 Redis 渠道缓存，异常返回 503 不放行（`ChannelSignatureGlobalFilter`）；匿名节目列表走 MySQL，详情/票档缓存读取失败回源 DB；下单幂等与库存写路径在 MySQL，不依赖 Redis，但提交订单仍受登录态影响；延迟关单队列不可写时由 DB 到期扫描兜底；库存权威在 DB | A3/A4/A5（确认没有"扣了库存但没订单/没释放"）；下单失败不应留下扣减流水 | `redis-down.ps1 -Action start`；等应用重连 5~10s；重跑断言 |
| 2 | Kafka 不可用 | `kafka-down.ps1 -Action stop` | 发件箱 `d_order_event` 先落库；发布器不可用或投递失败时，`OrderOutboxService.dispatch` 调用同一个 `OrderPersistenceService.complete` 同步落单，下单仍返回 200；消费者与 `order-create.DLT` 暂停；恢复后 `OrderOutboxRelayJob` 巡检重投/判死 | A3/A5（异步落单不丢单、判死事件必须触发释放库存）；恢复后 `d_order_event` 不应长期停在 0/1 | `kafka-down.ps1 -Action start`；等 15~30s 让 Outbox 重投；重跑断言 |
| 3 | 重复支付回调 | `duplicate-pay-callback.ps1 -OrderNumber ... -Token ... -Times 5` | `PaymentCallbackServiceImpl` 按 `outOrderNo` 查支付单并校验金额；`RefundPersistenceService.confirmPayment` 对支付单 CAS 1→3 只成功一次并写 PAID 通知；`PayOrderNotificationService` 至少一次重试；订单 `markPaid` CAS 1→3 幂等；座位确认由 `d_order_stock_task` 的 CONFIRM 任务幂等重试 | A2/A2B；订单与支付单最终都应为已支付，且不会重复扣减/重复确认 | 无需恢复；脚本自动校验最终状态，再跑一次 A2/A2B |
| 4 | 支付回调与取消竞争（扩展） | 先取消订单，再投递回调 | 订单 `markPaid` 返回 `40902`；`PayOrderNotificationService.notifyPaid` 先调 `RefundService.refund` 持久化整单退款申请，再确认 PAID 通知；退款成功后通知订单，订单保持已取消（`markRefunded` 对已取消订单直接返回），库存已由取消时的 RELEASE 任务释放，不会二次释放 | A4（取消/退款订单必须有释放流水）、A2B（PAID 支付单对应订单应为 3/4） | 查询退款单状态；必要时人工补偿 |
| 5 | 库存对账（日常兜底，非注入） | 等每日 03:00 `StockReconcileJob` 或手工比对 | 当前扣减写路径不维护 Redis 余票 Hash（库存权威在 MySQL）；`StockReconcileJob` 仅在 Hash 存在时比对并 `log.error`，不自动覆盖；三方对账由 `ReconcileJob` 只报告，`ReverseStockReconcileJob` 对已 FAILED 的请求补释放库存、其余落 `ORPHAN_DEDUCT`/`UNKNOWN` | A1B/A1C + `d_stock_log` 与 DB 余量核对；Redis Hash 存在时人工比对 | 按 `d_stock_log` 与对账结果人工修数，保留操作记录 |

> 相关实现：`OrderOutboxService.java`、`OrderPersistenceService.java`、`OrderMessagingConfig.java`、
> `OrderCreateDeadLetterListener.java`、`OrderTimeoutApplicationService.java`、`OrderStockTaskJob.java`、
> `StockDbService.java`、`PaymentCallbackServiceImpl.java`、`PayOrderNotificationService.java`、
> `StockReconcileJob.java`、`JwtAuthGlobalFilter.java`、`RateLimitGlobalFilter.java`。

## 4. 操作流程（推荐直接用 run-chaos.ps1）

### 4.1 环境准备

1. 启动完整服务（MySQL / Redis / Kafka / Eureka / gateway / 各业务服务），确认
   `GET http://localhost:8080/api/program/programs?page=1&size=1` 返回 `code=0`；
2. Docker 方式启动的组件用 compose 管理：`docker compose -f docker/docker-compose.yml ps`，
   容器名必须是 `ticket-redis` / `ticket-kafka`（脚本默认值，可用 `-ContainerName` 覆盖）；
3. 准备一个可登录用户、一个购票人、一个有足够库存的票档；
4. MySQL 客户端非必需：脚本会查找 `mysql.exe`（PATH / `C:\Program Files\MySQL\MySQL Server 8.x\bin`），
   找不到时 SQL 断言标记 SKIPPED 并给出手工执行方式（不判失败）。

### 4.2 交互式（手工压测）

```powershell
.\tools\chaos\run-chaos.ps1
```

按提示确认 → 脚本停组件 → 打印压测命令（含取 JWT/购票人命令）→ 你在另一个终端跑压测 →
回来按回车 → 脚本恢复组件 → 执行一致性断言 → 输出 PASS/FAIL。

### 4.3 自动模式（推荐用于回归）

```powershell
# 只演练 Redis：停 30 秒 → 恢复 → 断言（不自动压测）
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis -ObserveSeconds 30

# 自动执行压测（需要 JWT 和购票人ID；压测判定不通过是故障期间的预期现象）
$env:LT_JWT = '<登录 token>'
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis -RunLoadTest -Token $env:LT_JWT -TicketUserIds 12

# 重复支付回调 + 断言
.\tools\chaos\run-chaos.ps1 -Auto -Scenario callback -OrderNumber <订单号> -Token $env:LT_JWT
```

### 4.4 主要参数

| 参数 | 默认 | 说明 |
|---|---|---|
| `-Scenario` | `all` | `all` / `redis` / `kafka` / `callback` |
| `-Auto` | 关 | 跳过交互确认；故障窗口用 `-ObserveSeconds` |
| `-ObserveSeconds` | 30 | Auto 模式停故障后的等待秒数 |
| `-RecoveryWaitSeconds` | 10 | 恢复后等待应用重连/Outbox 重投的秒数 |
| `-RunLoadTest` | 关 | 自动执行 `LoadTest.java`（需 `-Token` + `-TicketUserIds`） |
| `-BaseUrl` | `http://localhost:8080` | 网关地址 |
| `-Layout` | `auto` | `auto` / `sharded` / `single-db`；auto 按库表存在与最新写入时间判断 |
| `-MySqlExe` | 自动查找 | 显式指定 mysql 客户端 |
| `-OrderNumber` | 空 | callback 场景必填，否则跳过 |

### 4.5 判定规则

- 每条断言**违规明细 0 行 = PASS**；
- 有基线时只判"恢复后 - 基线 > 0"为 FAIL；历史违规显示为 WARN（不新增就不判失败）；
- 任一组件恢复失败、任一断言新增违规、callback 校验失败 → 整场 FAIL（退出码 1）；
- mysql 缺失导致断言 SKIPPED 时整场可 PASS，但摘要会明确标出"跳过项 = 未验证"，不能当作已验证。

## 5. 一致性断言清单（check-consistency.sql）

SQL 支持两种布局（服务默认分片；`--spring.profiles.active=single-db` 为单库）：
- 分片：`ticket_order_0/1.d_order_0..3`、`ticket_order_0/1.d_order_event_0..3`、`ticket_pay_0/1.d_pay_bill_0..1`
- 单库：`ticket_order.d_order` / `d_order_event`、`ticket_pay.d_pay_bill`
- 库存、票档、`d_stock_log` 始终在单库 `ticket_program`

| ID | 断言 | 预期 | 误报窗口与说明 |
|---|---|---|---|
| A1 | `d_stock_log` 累计扣减量 > 票档 `total_stock` | 0 行 | 题设口径；退票释放后重售会让累计扣减合法超过总库存，命中先人工复核 |
| A1B | 净扣减（扣减 - 释放） > `total_stock` | 0 行 | 无歧义的超卖；建议以这条为准 |
| A1C | `d_ticket_category.remain_stock < 0` 或 `> total_stock` | 0 行 | DB 余量是库存权威；越界说明扣减/回补链路或被手工改坏 |
| A2 | 订单 `status=3` 但没有 `status=3` 的支付单 | 0 行 | 60s 缓冲，排除"支付单已 PAID、订单回调在重试"的在途态 |
| A2B | 支付单 `status=3`，但订单不存在或订单状态不是 3/4 | 0 行 | 60s 缓冲；订单 3=已支付、4=已退款（退款流程会把支付单同步为 4） |
| A3 | 有扣减流水但订单不存在，且无释放流水 | 0 行 | 10 分钟缓冲覆盖发件箱 `dead-after-seconds`(默认 180s) 的最坏判死；已有释放流水说明是补偿动作，不算丢单 |
| A4 | 已取消(2)/已退款(4) 订单缺释放流水 | 0 行 | 5 分钟缓冲覆盖取消/退款的补偿重试 |
| A5 | 发件箱事件 `status=3`(已判死) 但扣减流水未释放 | 0 行 | 10 分钟缓冲；判死必须触发库存释放（补偿请求最终转 FAILED 并释放；无对应请求/订单的遗留事件入库存 RELEASE 任务）。FAILED 幂等键保留失败结果，重做需新 token |

SQL 输出协议：每条断言先打印 `@@ASSERT:<ID>` 标记，随后是违规明细；`run-chaos.ps1` 据此解析。
`d_order_event` 表不存在（老库）时 A5 自动跳过。

手工执行（只复制其中一段，两个 LAYOUT 段互斥）：

```powershell
& 'C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe' `
    --host=127.0.0.1 --port=3306 --user=ticket --database=ticket_program -N -B < .\core-section.sql
```

## 6. 演练记录模板

| 字段 | 内容 |
|---|---|
| 日期/环境 | 例如 2026-12-09 / 本机 Docker / 分片模式 |
| 注入组件 | Redis / Kafka / 重复回调 |
| 故障窗口 | 例如 stop 后 60s |
| 压测参数 | 场景、并发、时长、是否关闭限流、票档库存 |
| 压测结果 | QPS、成功率、失败分类（429/40903/5xx） |
| 恢复耗时 | 容器 healthy 用时 + 应用重连/Outbox 重投等待 |
| 断言结果 | A1/A1B/A1C/A2/A2B/A3/A4/A5 各自的 基线/恢复后/新增 |
| 结论 | PASS/FAIL + 证据（日志行、JSON 文件、SQL 输出） |

## 6. 实测记录（2026-12-09）：一致性断言（无 Docker）

> 本节对应 2026-12-09 的版本（当时 Redis 余票缓存参与写路径，尚无 `d_order_request`/发件箱改造）。
> 数字与 Redis 对照仅作历史基线，不代表当前 HEAD 的容量或实现口径。

**跑的是什么**：全量链路（ES + Kafka 异步落单 + 订单分库分表）跑完 409 笔并发下单后，
执行 `check-consistency.sql` 的分片布局 CORE + OUTBOX 段。**没跑的是**：停 Redis / 停 Kafka 的故障注入。

| 断言 | 含义 | 结果 |
|---|---|---|
| A1 / A1B | 超卖（宽松 / 严格口径） | **PASS**（0 违规） |
| A1C | 票档余量越界 | **PASS** |
| A2 / A2B | 已支付订单缺支付单 / 支付单对不上订单 | **PASS** |
| A3 | 有扣减流水但订单不存在且未释放 | **1 条违规，时间戳 2026-12-08 19:48**（早于本次压测，历史数据） |
| A4 | 已取消/已退款订单缺释放流水 | **2 条违规，时间戳 2026-12-08 22:44 / 2026-12-09 11:50**（均为历史数据） |
| A5 | 发件箱已判死但库存未释放 | **PASS** |

配套核对（比断言更直接）：409 笔订单 → 409 条扣减流水、`remain_after` 从 998 连续降到 590、
当时 Redis 与 DB 库存都等于 590、发件箱 410 条全部 `status=2`（已确认）、无 status 0/1/3 积压。

**复现**（不需要 Docker）：

```powershell
# 先把链路跑起来（全量：需要 Kafka/ES 可用）
.\tools\loadtest\start-chain.ps1
# 压测
java tools\loadtest\LoadTest.java --scenario order-create --token <JWT> `
    --program-id 1001 --category-id 2001 --ticket-user-ids <购票人ID> `
    --concurrency 10 --duration-seconds 15
# 断言（自动判定分片/单库布局，输出 PASS/FAIL，有违规时退出码 1）
.\tools\chaos\assert-consistency.ps1
```

> 判定提醒：A3/A4 的违规行若为历史数据，**不能单独看绝对数量**。正确做法是压测前后各跑一次，
> 比较「新增违规行」是否为 0；`docs/performance.md` 6.3 就是按这个口径记录的。

## 7. 已知限制

1. **部分实测**：一致性断言（第 6 节，2026-12-09 历史版本）与故障验收（2026-12-12，见文末）已执行；2026-12-12 的场景仍可参考，
   但当前 HEAD 之后仍有改动，演练请重跑 `.\tools\chaos\run-chaos.ps1` 并按本文第 3 节核对后回填。
2. 脚本按 `docker/docker-compose.yml` 的容器名编写；本机若用 Windows 服务/Memurai/外置 Kafka，
   需要手动启停服务（脚本会给出提示，不假设一定存在容器）。
3. `check-consistency.sql` 里的 60s/5min/10min 缓冲是经验值；若调整过
   `ticket.order.outbox.dead-after-seconds` / 超时关单时间，请同步调整。
4. 断言只覆盖"库存/订单/支付/发件箱"的最终一致，不覆盖网关限流、缓存命中率等功能正确性；
   后者看日志与指标。
5. 本机历史测试数据可能已有 A3/A4 违规；未清理前请使用基线对比模式（`run-chaos.ps1` 默认行为）。

## 2026-12-12 一致性验收

> 本节为 2026-12-12 的版本记录，场景与结论可作参考；当前 HEAD 的预期行为以第 3 节为准。

环境使用隔离 MySQL 8.4、Redis 7.4、Kafka 3.9.1，支付通过 Mock 渠道。数据库按旧表升级，
另验证新库初始化及没有主场次的旧座位回填。业务服务经 HTTP 交互，检查数据库副作用。

| 注入或并发场景 | 本轮实测结果 |
|---|---|
| 库存服务已提交，订单服务还未写 Outbox 时杀停 JVM | 重启后相同订单号建单，一条订单和一条扣减流水 |
| Kafka 停机 | 使用同一个建单事务走同步降级 |
| 强制建单写入失败，再重投两次 Kafka 消息 | 进入真实 DLT，扣减与释放各一条，晚到消息没有创建订单 |
| 停止 Redis 和节目服务 | 数据库到期扫描关单，释放任务保留。恢复后确认回补 |
| Mock 已完成渠道退款，本地退款事务写入被拒绝 | 重启后按原退款号查单，只有一条渠道回执，退款、订单与库存收敛 |
| 关单后支付回调、重复回调、并发退款 | 取消订单原路退款；同单只释放一次，同一退款号只产生一条渠道记录 |
| 同一座位跨场次和同场次争抢 | 两场各成功预占一张 `A-01`。5 个账号争抢同场 `A-02`，只有一个成功 |
| 反查孤立扣减 | 没有可确认补偿状态时记录异常，有合法终态后才释放 |
| 单库 HTTP 链路 | 建单、支付、退款、状态通知和对应库存流水通过 |

复现中通过数据库行校验断点，抛错触发器仅用于隔离数据库。渠道验签、真实到账及生产压测需另行验证。
