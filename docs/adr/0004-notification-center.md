# ADR-0004：独立通知中心与 RabbitMQ 异步边界

## 状态

已采纳（2026-12-19）。

## 背景

ADR-0003 把 12 个部署单元收敛为 8 个，并移除了只服务内部桥接的 Kafka 与旧发件箱。
那之后订单落库、支付成功、出票、退款台账与改签状态都已经在交易核心本地事务内完成。

但交易成功后还有一类用户可见的外部副作用：发送站内信、邮件和短信，并在前端实时提醒未读数。
如果把这些动作直接写进交易核心：

1. 邮件/短信供应商的延迟、抖动和失败会拖住支付回调、退票和改签接口；
2. 交易事务需要关心渠道模板、重试、死信和用户已读，职责边界被污染；
3. 通知需要独立查询历史、实时推送、多实例广播与管理端重放，与交易数据的访问模式不同；
4. 交易服务不再调用用户服务之后，通知联系方式也需要独立的演进空间。

因此需要一条**只服务用户通知**的异步边界：交易事务只在本机数据库里留下“要发通知”的事实，
由独立通知中心完成投递。它不是恢复 ADR-0003 中被删除的 Kafka 内部交易桥接。

## 决策

### 1. 独立部署单元与契约

- 新增 `ticket-notification-service`（8089，独立库 `ticket_notification`）与 `ticket-notification-api`
  事件契约模块；部署单元由 8 个增加到 **9 个**。
- 交易核心处理支付出票、按票退款、同价改签成功时，分别产生
  `TICKET_ISSUED`、`TICKET_REFUNDED`、`TICKET_CHANGED` 事件；事件由契约模块统一定义，
  载荷是交易核心在该次成功事务里生成的展示快照，通知服务不回查交易库。
- 通知服务只依赖网关令牌与公共组件，不反向调用交易、用户或支付服务；真实邮件/短信供应商接入留到后续。

### 2. RabbitMQ 与交易通知 Outbox

- 使用 RabbitMQ 4（`rabbitmq:4-management`），交换机 `ticket.notification.exchange`、
  主队列 `ticket.notification.queue`、死信交换机/队列 `ticket.notification.dlx` / `ticket.notification.dlq`。
- Spring Boot 4.2 中 `spring-boot-starter-rabbitmq` 才是经典 RabbitMQ/Spring AMQP 入口；
  `spring-boot-starter-amqp` 已改为通用 AMQP 1.0 支持，不使用它。
- 交易核心新增 `d_trade_notification_outbox`（放在 `ticket_order_0` 单表），事件在
  `TicketIssuanceService.issue`、`TicketRefundPersistenceService.complete`、
  `TicketChangePersistenceService.complete` 的本地事务内追加，与业务状态同成同败。
- 交易侧 relay 每秒扫描到期行，按 `claim_token` 多实例抢占，发布后等待 publisher confirm：
  确认成功置 `SENT`；broker 不可用/确认超时则递增尝试次数、记录错误并按 2s 起步、30s 封顶的退避继续重试。
  通知事件是外部副作用，不设判死；支付/退款/改签主事务不会等待 RabbitMQ。
- 事件幂等键使用确定性业务号：`TICKET_ISSUED:<orderNumber>`、
  `TICKET_REFUNDED:<refundNo>`、`TICKET_CHANGED:<changeNo>`。
- 生产者与通知服务都声明同一组队列拓扑，通知服务晚启动时队列已经存在；两边参数保持一致。

### 3. 通知中心消费与落库

- 通知服务采用手动 ack；反序列化或业务消费异常时在监听器内有限重试（默认 3 次、300ms 间隔），
  耗尽后把原始消息、最后错误和尝试次数写入 `d_notification_dead_letter`，再 ack 原消息。
  只有死信落库本身失败时才拒绝消息，由 RabbitMQ DLX 转入死信队列兜底。
- 主消费用例按 `event_id` 幂等：先查、再落库；并发重复投递撞唯一索引时按幂等成功处理。
  一个事件同时写 `d_notification` 与站外投递任务，二者在同一本地事务内。
- **站内信始终必发**；邮件/短信走通道 SPI，默认每个事件生成 `EMAIL` + `SMS` 两条投递任务，
  `ticket.notification.channels.default-channels` 与 `event-channels` 可按事件类型调整。
  `d_notification_preference` 按 `user_id` 唯一保存用户的邮件/短信开关，没有记录时默认两项开启；
  创建投递任务时按偏好跳过关闭的通道，站内信不受影响。偏好只影响之后消费的事件，已经创建的投递任务不回溯取消。
  当前只有 `MockEmailNotificationChannel` / `MockSmsNotificationChannel`，收件人是按用户 ID 生成的假地址。
- 投递任务表 `d_notification_delivery` 按 `(event_id, channel)` 唯一；dispatcher 使用租约抢占与退避重试，
  达到 `max-attempts` 后进入 `FAILED`。管理端可以查看最终失败投递并人工重试。
- 管理端提供死信分页与重放 API（`/notification/admin/dead-letters`）和静态管理页
  （`/api/notification/admin/index.html`，仅管理员）。重放把原始消息重新发布到主队列，
  以读取时的 `attempts` 作条件标记 `REPLAYED`；消费端在重放期间再次失败会把记录恢复为待处理，
  条件更新失败，不会把新失败误标成已恢复。
- 管理端另提供失败投递分页与重试 API：`GET /notification/admin/deliveries` 只返回 `FAILED`，
  `POST /notification/admin/deliveries/{id}/retry` 把 `FAILED` 重置为 `PENDING`、attempts 清零、
  `next_retry_at=now` 并清空错误/租约，由 dispatcher 异步执行。条件更新保证已成功或已重试记录不会被重复重置；
  静态页同时展示死信和失败投递两个区域。

### 4. 实时未读与前端

- 未读数通过 SSE 端点 `GET /notification/notifications/stream` 推送，事件名 `unread`，首帧立即返回当前值。
- 未读数变化由事务提交后的 `@TransactionalEventListener(AFTER_COMMIT)` 触发；先推本实例连接，
  再通过 Redis Pub/Sub 频道 `ticket:notification:unread` 通知其他实例；消息携带实例标识，
  本实例收到自己发布的消息时忽略，避免重复推送。
- 连接注册表按用户维护多个标签页，断线/超时/发送失败时移除；定时发送 SSE 注释心跳防代理断开。
- 前端新增铃铛角标、`/notifications` 通知列表与已读操作，以及当前用户的邮件/短信偏好开关；
  HTTP 列表/未读接口仍是数据权威，SSE 只是实时增量。

### 5. 指标

- 使用 Micrometer 计数器：`ticket.trade.notification.outbox.publish{event_type,outcome}`、
  `ticket.notification.consume{event_type,outcome}`、
  `ticket.notification.delivery{channel,outcome}`、`ticket.notification.dead_letter{reason}`；
  通过各服务的 `/actuator/metrics` 暴露。
- 标签只使用事件类型、渠道、结果等低基数字段，不记录 eventId/userId。

## 影响

- 有利：交易核心不感知渠道和 SSE；通知中心拥有独立库、独立消费与投递状态、管理端与前端入口；
  RabbitMQ 故障不会回滚支付/出票/退款/改签，事件留在发件箱恢复后补发；重复投递靠事件幂等键只生效一次。
- 代价：新增 RabbitMQ、通知库与 Redis Pub/Sub 运维面；系统保证的是**至少一次投递 + 消费幂等**，
  而非 exactly-once。通知事件积压、死信与失败投递需要看管理端和指标。
- 边界：当前退款事件只覆盖按票退票（`TICKET_REFUNDED`）；出票失败自动整单退款仍走原补偿链路，
  尚未产生通知。真实邮件/短信与用户联系方式接入后，`NotificationRecipientResolver` 与通道实现需要替换。
- 观测边界：通知事件经 RabbitMQ 投递时不携带 HTTP `traceparent`，通知侧通过 `eventId`、日志与
  Micrometer 指标排查；交易主链仍保留 HTTP trace。若后续要求端到端调用链，需要在消息头与监听器上补齐上下文传播。
- 偏好边界：`PUT /notification/preferences` 只在下一次消费事件创建投递任务时生效；偏好关闭不会撤回已入队或已失败的投递任务。
- 与 ADR-0003 的关系：Kafka 与“交易内部桥接”的移除结论保持有效；RabbitMQ/通知 Outbox 是新增的、
  有明确外部消费场景的通知边界。

## 验证

- 单测覆盖事件模板、消费幂等、通道路由、用户偏好过滤、失败投递分页/重试、死信重放与 Redis 广播过滤。
- `ticket-integration` 的 `TicketStack` 启动 Testcontainers RabbitMQ；`CommerceIT` 断言出票/退款通知、
  重复消费幂等、消费失败重试与死信落库、管理端重放、失败投递人工重试、用户偏好关闭短信后只生成邮件任务、
  SSE 首帧/已读/新通知推送、管理页与指标端点。
- `NotificationOutageIT` 暂停并恢复 broker，验证支付/出票仍成功、Outbox 保留待投递事件并在恢复后补发。
