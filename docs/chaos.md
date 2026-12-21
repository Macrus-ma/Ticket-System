# Ticket-System 故障注入与一致性验证

> 当前架构（2026-12-19 起，见 [ADR-0003](adr/0003-service-consolidation.md)、[ADR-0004](adr/0004-notification-center.md)）：
> 部署单元先由 12 个收敛为 8 个，随后新增通知中心（当前 9 个）；订单与票务合并为 `ticket-trade-service`，
> 旧 Kafka 与旧发件箱已移除；通知中心使用独立的 RabbitMQ + 通知 Outbox，只服务用户通知。
> 本文第 1–5 节的预期行为按当前代码维护；第 6 节起是历史版本实测记录，按日期明确标注，不作为当前版本验收。

## 1. 目的与边界

- 目的：在**本地/测试环境**主动制造依赖故障，验证业务链路仍然正确（不超卖、不重复出票/核销、库存与订单/支付最终一致），并留下可复现证据。
- 允许的注入：停止/恢复 `ticket-redis` 容器；重复投递 Mock 支付回调。
- 明确不注入：生产环境、真实支付渠道、数据删除。
- Kafka 相关场景已随旧 Kafka 移除而删除：`order-create` / `order-paid`、DLT、旧发件箱与 `tools/chaos/kafka-down.ps1` 不再存在。原 Kafka 场景证明的“内部异步桥接不丢单”已由交易核心本地事务替代；通知中心的 RabbitMQ 故障由 `NotificationOutageIT` 用暂停/恢复 broker 验证，不通过旧 Kafka 脚本注入。

## 2. 脚本清单

| 脚本 | 用途 |
|---|---|
| `tools/chaos/run-chaos.ps1` | 编排：预检 → 记录基线 → 故障注入/恢复 → 一致性断言对比 → PASS/FAIL 摘要 |
| `tools/chaos/redis-down.ps1` | 停止/启动/查看 `ticket-redis` 容器并等待健康 |
| `tools/chaos/duplicate-pay-callback.ps1` | 对已创建的支付单重复投递 Mock 回调，验证支付单/订单幂等 |
| `tools/chaos/assert-consistency.ps1` | 从 SQL 抽取 CORE 断言段执行，输出 PASS/FAIL；`-Layout auto/sharded/single`；不依赖 Docker |
| `tools/chaos/check-consistency.sql` | 一致性断言 SQL（A1~A4；按分片/单库两套布局抽取） |

## 3. 故障注入矩阵

| # | 注入 | 命令 | 预期行为 | 关注断言 | 恢复 |
|---|---|---|---|---|---|
| 1 | Redis 不可用 | `redis-down.ps1 -Action stop` | 限流 fail-open（可配置）、会话校验失败返回 503 不静默放行、节目缓存回源 MySQL、订单延迟队列写入失败由数据库到期扫描兜底；下单/支付/出票主链不依赖 Redis 写库存 | A1/A1B/A1C/A2/A2B/A3/A4 | `redis-down.ps1 -Action start`，等 15~30s 让应用重连；重跑断言 |
| 2 | 重复支付回调 | `run-chaos.ps1 -Scenario callback -OrderNumber <订单号> -Token <JWT>` | 支付单按 `outOrderNo` 幂等、订单 CAS 1→3、交易核心记录任务后幂等出票；重复回调不产生第二张支付单/票/重复退款 | A2/A2B | 回调结束后重跑断言 |
| 3 | RabbitMQ 不可用（集成测试，无 Chaos 脚本） | `mvn -Pintegration verify -Dit.test=NotificationOutageIT` | 暂停 broker 时支付回调/订单已支付/出票仍成功，通知 Outbox 保持待投递；恢复后 Outbox 重试并补发通知，投递任务完成 | 订单状态 3、票存在、通知与投递最终完成；`ticket_notification` 无丢事件 | `NotificationOutageIT` 自行恢复容器并清理 |

> 远程依赖 `program`（库存）与 `pay`（支付渠道）的失败由持久任务重试与三方对账覆盖；当前 Chaos 脚本聚焦第 1、2 项可重复注入的场景，第 3 项是 Testcontainers 集成测试里的 broker 暂停/恢复演练，不手工操作容器。

## 4. 操作流程（推荐直接用 run-chaos.ps1）

### 4.1 环境准备

1. 启动完整服务（MySQL / Redis / Eureka / gateway / user / program / trade / pay / agent / admin，Nacos 可选），确认
   `http://localhost:8080/api/program/programs?page=1&size=1` 返回 `code=0`；
2. 容器名默认 `ticket-redis`（脚本可用 `-ContainerName` 覆盖）；
3. 可选：安装 MySQL 客户端（`mysql.exe`）以运行 SQL 一致性断言；未安装时 SQL 断言标记 SKIPPED 并打印手工命令。

### 4.2 交互式（手工压测）

```powershell
.\tools\chaos\run-chaos.ps1 -Scenario redis
# 按提示确认停止 Redis，手工/自动压测后按回车恢复，再执行断言
```

### 4.3 自动模式（推荐用于回归）

```powershell
# 只演练 Redis：停 30 秒 → 恢复 → 断言（不自动压测）
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis

# 自动执行压测（需要 JWT 和购票人ID；压测判定不通过是故障期间的预期现象）
.\tools\chaos\run-chaos.ps1 -Auto -Scenario redis -RunLoadTest -Token $env:LT_JWT -TicketUserIds 12

# 重复支付回调 + 断言
.\tools\chaos\run-chaos.ps1 -Scenario callback -OrderNumber <订单号> -Token $env:LT_JWT

# 仅运行一致性断言（不注入故障、不依赖 Docker）
.\tools\chaos\assert-consistency.ps1
```

### 4.4 主要参数

| 参数 | 默认值 | 说明 |
|---|---|---|
| `-Scenario` | `all` | `all` / `redis` / `callback` |
| `-Auto` | 关 | 不等待人工确认，故障窗口用 `-ObserveSeconds` 控制 |
| `-ObserveSeconds` | 30 | 自动模式下故障窗口等待秒数 |
| `-RecoveryWaitSeconds` | 10 | 恢复后等待应用重连/补偿任务收口的秒数 |
| `-RunLoadTest` | 关 | 是否在故障窗口内自动执行压测器 |
| `-Layout` | `auto` | `auto` / `sharded` / `single-db`（SQL 断言布局） |
| `-MySqlExe` | 自动查找 | 指定 mysql.exe 路径 |

### 4.5 判定规则

- 恢复后重跑一致性断言，并与基线对比：只有「比基线新增」的违规行才判本次演练失败（历史脏数据不误伤）。
- SQL 断言每个 marker 0 行 = PASS；MySQL 不可用时一致性断言标记 SKIPPED（不等于通过）。
- 重复支付回调脚本失败时返回非 0，编排摘要中对应步骤 FAIL。

## 5. 一致性断言清单（check-consistency.sql）

| ID | 断言 | 预期 | 说明 |
|---|---|---|---|
| A1 | 超卖：`d_stock_log` 累计扣减量 > 票档总库存（题设口径） | 0 行 | 命中先人工复核 |
| A1B | 超卖（严格口径）：累计扣减 - 累计释放 > 票档总库存 | 0 行 | — |
| A1C | 票档余量越界：`remain_stock < 0` 或 `> total_stock` | 0 行 | — |
| A2 | 已支付订单（status=3）缺 PAID 支付单 | 0 行 | 60 秒缓冲覆盖支付通知重试窗口 |
| A2B | PAID 支付单对应订单不存在，或订单既不是已支付(3)也不是已退款(4) | 0 行 | 同上 |
| A3 | 有扣减流水但订单不存在，且无释放流水（丢单/库存泄漏） | 0 行 | 10 分钟缓冲覆盖远程库存补偿重试 |
| A4 | 已取消(2)/已退款(4) 订单缺释放流水 | 0 行 | 5 分钟缓冲覆盖取消/退款补偿重试 |

布局：

- 分片：`ticket_order_0/1.d_order_0..3`、`ticket_pay_0/1.d_pay_bill_0..1`；票务单表在 `ticket_order_0`；
- 单库回退：`ticket_order.d_order`、`ticket_pay.d_pay_bill`（建表脚本见 `sql/single-db/`，已同步票务单表并去掉发件箱表）。

发件箱 A5 断言已随 `d_order_event` 移除，当前不再存在；`assert-consistency.ps1` 与 `run-chaos.ps1` 也已同步去除 OUTBOX/A5 逻辑。

## 6. 演练记录模板

| 项 | 内容 |
|---|---|
| 日期 / Git 版本 | — |
| 注入组件 | Redis / 重复支付回调 |
| 压测参数 | 并发 / 时长 / 场景 |
| 恢复耗时 | 容器 healthy 用时 + 应用重连/补偿等待 |
| 一致性断言 | A1/A1B/A1C/A2/A2B/A3/A4 基线/恢复后/新增 |
| 结论 | PASS/FAIL + 证据路径（JSON/日志） |
| 备注 | 降级口径与管理端配置 |

## 7. 历史实测记录（已归档）

> 以下记录对应旧版本（12 服务 + Kafka/发件箱，或更早的 Redis 写库存版本），当前 HEAD 已删除 Kafka 与发件箱，**不作为当前版本验收**。
> 当前验证入口：第 4/5 节脚本与 `mvn -B -ntp -Pintegration verify`。

### 7.1 2026-12-12 一致性验收

环境使用隔离 MySQL 8.4、Redis 7.4、Kafka 3.9.1，支付通过 Mock 渠道，数据库按旧表升级。

- 「库存服务已提交、订单尚未写 Outbox 时杀停 JVM」：重启后同一订单号建单，最终一条订单、一条扣减流水；
- 「Kafka 停机」：通过同一建单处理器同步降级，下单仍成功；
- 「强制建单写入失败后重投两次 Kafka 消息」：进入 DLT，扣减与释放各一条，晚到消息未创建订单。

这些场景验证的是已移除的 Kafka/Outbox 设计；当前架构下订单与票务分别提交本地事务，不再存在“Kafka 消息与订单落库”的窗口。

### 7.2 2026-12-09 一致性基线（Redis 写库存旧版本）

当时全量链路（ES + Kafka 异步落单 + 订单分库分表）完成 409 笔并发下单后执行分片布局 CORE + OUTBOX 段：
A1~A5 全部 PASS，Redis 与 DB 库存一致（590），发件箱 410 条全部已确认、无 0/1/3 积压。
该版本 Redis 余票缓存参与写路径、尚无 `d_order_request`/发件箱后的本地事务拆分，仅供历史对比。

## 8. 已知限制

1. 脚本按 `docker/docker-compose.yml` 的容器名编写；本机若用 Windows 服务/Memurai 等非容器方式，请改用对应启停方式或 `-ContainerName`；
2. 调整超时/重试阈值（关单时间、补偿任务间隔）后，断言中的时间缓冲要同步调整；
3. 断言覆盖库存/订单/支付的最终一致，不覆盖网关限流、缓存命中率等功能正确性；
4. Redis 故障窗口内限流/会话的降级行为取决于环境变量（`GATEWAY_RATE_LIMIT_FAIL_OPEN` 等），不能把某次观察当作固定行为；
5. 当前不提供 program/pay 进程级故障注入脚本；对应一致性由持久任务重试与三方对账持续校验。
