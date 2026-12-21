# ADR-0003：微服务边界收敛与内部 Kafka 链路移除

> 交易跨库事务边界已由 [ADR-0005](0005-trade-consistency.md) 更新。下文保留原决策背景。

## 状态

已采纳（2026-12-19）。

> 后续变更（2026-12-19）：新增独立通知中心 `ticket-notification-service`，使用 RabbitMQ + 通知 Outbox
> 处理出票/退款/改签的用户通知，当前部署单元为 9 个，详见 [ADR-0004](0004-notification-center.md)。
> 本 ADR 中“移除 Kafka、订单与票务合并为本地事务”的决策保持不变；新的消息队列只服务于通知这一外部副作用。

## 背景

项目原有 12 个可部署单元：gateway、eureka、user、base-data、program、order、pay、ticket、agent、mcp-server、customize、admin。
按代码事实复盘后，发现三类问题：

1. **交易核心被拆在多个服务里**：下单时 order 服务要远程调用 ticket（准入/限购）、user（购票人）、program（节目与库存），
   支付成功后通过 `order-paid` Kafka 事件通知 ticket 出票，退票时由 ticket 反向调用 pay、program、order 做补偿。
   为此引入了 6 个 Feign 契约、35 个内部端点、15 个定时任务，以及 `d_order_event` / `d_order_paid_event` 发件箱、
   死信补偿、跨服务对账等大量一致性设施。
2. **外围服务收益低**：base-data（36 个类、2 张表）、customize（17 个类、1 张表）、mcp-server（9 个类）、
   admin（15 个类）都各自占一个进程、镜像、端口、配置与注册；mcp-server 与 agent 还直接共享 `ticket_agent.d_operation_log`。
3. **Kafka 只服务内部桥接**：`order-create` 与 `order-paid` 两个主题的消费者都在本项目内，分别是 order 自己与 ticket；
   `local-complete-enabled` 默认又已经让下单走本地落库。订单与票务合并后，这两个主题不再有任何真实消费方。

## 决策

将 12 个部署单元收敛为 8 个：

| 部署单元 | 变化 |
|---|---|
| ticket-gateway | 保留；路由 `/api/base-data/**` 指向 `ticket-user-service`，`/api/customize/**` 指向 `ticket-admin-service`，`/api/order/**`、`/api/ticket/**` 指向 `ticket-trade-service` |
| ticket-eureka-server | 保留服务注册发现 |
| ticket-user-service | 吸收 base-data：合并 `d_area`、`d_channel` 到 `ticket_user` 库，保留原 `/base-data/areas`、渠道管理接口 |
| ticket-program-service | 保留：ES 搜索、缓存、库存、排座是真实的独立读伸缩域，库存远程扣减/释放与对账继续保留 |
| ticket-trade-service | 合并原 order-service 与 ticket-service（下单准入/限购风控、订单、支付通知回写、出票、退改签、核销）；共享一个 ShardingSphere 数据源与本地事务 |
| ticket-pay-service | 保留：支付渠道是真实的外部异步边界，有自己的分库分表、回调与退款状态机 |
| ticket-agent-service | 吸收 mcp-server：MCP 作为内部模块继续暴露 `/mcp`，agent 的 MCP 客户端指向自身 8086 端口 |
| ticket-admin-service | 吸收 customize：限流规则表迁入 `ticket_admin` 库，前端 `/api/customize/admin/rules` 路径不变 |

同时做出以下取舍：

- **删除 Kafka 运行时与 Outbox 链路**：去掉 `order-create` / `order-paid` 主题、DLT、`d_order_event`、`d_order_paid_event` 表、
  两个 relay job、Kafka 生产者/消费者与相关测试，compose 与 Chaos 工具同步移除 Kafka。系统仍保留：
  订单幂等（clientToken + 唯一键 + 请求状态机 + Redis 延迟队列）、远程库存预占与释放、库存/支付/订单对账、
  支付服务通知重试与退款重试、票务退款/改签对远程步骤的重试。
- **保留 Eureka + Nacos 分工**：Nacos 仅做配置中心（项目已有自研 ConfigData 客户端），Eureka 仅做服务发现。
  Maven Central 上 Nacos discovery starter 最新为 2025.1.0.0，与本项目的 Spring Cloud 2026.0.0 / Spring Boot 4.2 不同代；
  为少一个只有 1 个类的 Eureka 进程再手写服务发现、心跳与 LoadBalancer 适配，成本与风险大于收益。
- **数据布局**：原 `ticket_ticket` 库的 12 张票据/额度/风控/核销/退改表作为 ShardingSphere `!SINGLE` 单表并入
  `ticket_order_0`，订单分片表保持 2 库 × 4 表不变；`ticket_order` 仍作为 single-db 回退库。原 `ticket_base_data`、
  `ticket_customize` 库分别并入 `ticket_user`、`ticket_admin`。
- **服务身份**：新增 `ticket-trade-service` 密钥，移除 `ticket-order-service` 与 `ticket-ticket-service`；
  `OrderClient`/`TicketClient` 指向 `ticket-trade-service`，并用不同 `contextId` 避免 Feign 配置冲突。

## 影响

- 有利：订单准入、限购额度、订单落库、支付成功出票、退款台账/票状态/额度/库存（票务侧）都在 trade 的本地事务内；
  删除两张发件箱表、Kafka 容器与两条内部消息链；部署单元由 12 降到 8；内部调用与补偿代码显著减少。
- 代价：原 12 服务的分布式展示内容（Kafka、Outbox、服务间补偿、多服务链路追踪范围）减少；
  trade 进程锁窗口与发布影响面变大，需要保持“远程调用（program/pay）在本地事务之外”的约束；
  program 与 pay 仍是分布式边界，跨服务一致性机制仍需长期维护。
- 未改变：对外 HTTP API 与前端路径、字段、行为；网关限流规则路径；MCP `/mcp` 端点；支付/节目服务契约。

## 后续触发条件

只有在满足“独立扩容、独立发布、独立团队、故障隔离”至少一条时再拆分：

| 触发条件 | 拆分方向 |
|---|---|
| 节目搜索/详情读流量成为独立瓶颈 | 拆 program 读侧（搜索、缓存、查询），库存写入与交易核心保持本地事务 |
| 接入真实支付渠道、合规隔离或独立支付团队 | 维持/加强 pay 独立，必要时拆渠道适配层 |
| 票务履约出现独立团队或独立扩容诉求 | 将票务模块从 trade 拆出，通过事件/补偿对齐一致性 |
| MCP 工具被外部系统直接消费 | 将 MCP 从 agent 拆为独立部署（当前内部同库、同进程） |
