# 票务闭环：出票、票夹、退改与实名核销

> 对应模块：`ticket-trade-service` 的票务模块（原 ticket-trade-service，8084 / `ticket_order_0`）。
> 本文描述支付成功后的电子票生命周期，与 [服务实现规格](02-service-spec.md) 的分层约定配套使用。

## 1. 服务职责

票务模块与订单合并为交易核心，负责下单准入与支付成功之后的全部票务能力；不保存用户密码，订单退款台账与票状态在同一本地事务内更新：

- 下单准入：风控规则/黑名单、图形验证码挑战、按账号与证件的实名限购额度预占；
- 出票：支付回调回写订单已支付时在同一本地事务内幂等生成电子票，定时补票兜底，出票超时自动整单退款；
- 票夹：电子票分页/详情、服务端签名二维码、退款试算；
- 按票退票：手续费规则、支付部分退款编排、释放库存/额度、写订单退款台账、失败重试；
- 改签：同节目任意场次/票档、每票一次、开演前 2 小时，只结算票价差（补款/退差/超时撤销/迟到支付退款），扣新库存后放旧库存并迁移额度；
- 实名核销：核销员/管理员角色与场次授权、开演前 2 小时至开演后 30 分钟窗口、失败也审计；
- 管理端：限购覆盖、风控规则、黑名单、出票超时补票、核销员授权。

票务单表（原 `ticket_order_0` 库）已并入交易核心数据源 `ticket_order_0`，表结构见 [sql/03_ticket_trade.sql](../../sql/03_ticket_trade.sql)（通过 ShardingSphere `!SINGLE` 路由）。
订单与票务共享本地事务；支付（pay）、节目（program）、用户（user）仍为远程服务，通过 Feign 交互。

## 2. 数据表

| 表 | 用途 |
|---|---|
| `d_ticket` | 电子票：票码、订单号、购票人、场次/票档/座位快照、实名信息、状态（1 可入场、2 已核销、3 退款中、4 已退款、5 改签处理中）、改签次数、核销/退款时间 |
| `d_ticket_quota_holder` | 按订单 + 购票人的额度占位，状态 1 预占、2 已确认、3 已释放 |
| `d_ticket_quota_account` / `d_ticket_quota_identity` | 账号维度、证件维度每场用量与原子限购 |
| `d_ticket_purchase_rule` | 节目级限购与核销时间窗覆盖 |
| `d_risk_rule` / `d_risk_blacklist` / `d_risk_decision` | 风控规则、黑名单、每次准入决策审计 |
| `d_ticket_verify_log` | 核销/撤销审计（成功与失败都落库） |
| `d_ticket_verifier_assignment` | 核销员按节目/场次授权，0 表示不限定 |
| `d_ticket_refund` | 票级退款或出票失败整单退款申请与重试任务，`refund_no` 唯一 |
| `d_ticket_change` | 改签申请、票价差结算与补款/退差重试任务，记录原/目标场次、票档、座位、票价差、支付单号、退款请求号/状态、过期时间与失败原因 |
| `d_trade_notification_outbox` | 通知事件发件箱（与出票/按票退款/改签成功事务同写；由通知中心 RabbitMQ 链路消费，见 ADR-0004） |

## 3. 关键流程

### 3.1 下单准入与额度

交易核心生成订单号后本地调用 `PurchaseAdmissionService`（对应 `POST /internal/tickets/purchase-admissions`，端点保留）：

1. 读取用户注册时间、购票人证件哈希、设备/IP 与黑名单；
2. 按 `REJECT > CHALLENGE > ALLOW` 运行风控规则，挑战通过用户服务校验图形验证码；
3. 账号维度（默认每场 6 张）与证件维度（默认每场 1 张）在数据库条件更新中预占，超过上限返回 `40905`；
4. 同一订单号重复调用返回原结果，不重复占额度。

取消、超时关单或订单补偿调用释放接口，只释放仍处于 HELD 的占位；付费出票会确认占位。

### 3.2 支付成功出票与兜底

交易核心在 `markPaid` 本地事务里更新订单已支付、写库存确认任务，并直接调用 `TicketIssuanceService.issue`（按订单号幂等检查后逐票插入 `d_ticket`，同一事务确认额度占位）。
不再经过旧 Kafka/旧发件箱；出票成功后在**同一本地事务**追加一条 `TICKET_ISSUED` 通知事件到
`d_trade_notification_outbox`（ADR-0004），通知中心异步发送站内信与渠道消息，不阻塞也不回滚交易。
出票失败回滚订单状态，由支付通知重试继续推进。
若占位曾被过期回收，已支付订单仍会重新计入额度并强制确认（钱已经收了必须出票）。
票码是 16 位 Crockford Base32 随机串；二维码内容为 `TKT1.<票码>.<HMAC-SHA256>`，核销端先验签再查库。

定时巡检本地查询已支付订单（`OrderQueryService.listPaidOrders`，对应 `GET /internal/orders/paid` 端点仍保留）：

- 没有票且没有准入占位的历史/丢事件订单 → 幂等补票；
- 有准入占位且支付超过 15 分钟仍无票 → 自动发起整单退款（复用支付旧整单退款，由支付通知释放整单库存）；
- 管理端 `POST /ticket/admin/backfill` 可按支付时间起点人工补票，但不会给退款处理中/已成功订单补票。

### 3.3 按票退票

`POST /ticket/tickets/{ticketCode}/refund` 先试算手续费，冻结票（可入场→退款中）并写退款任务，再按顺序执行：

1. 支付服务 `POST /internal/refunds`，带 `refundRequestNo`，按请求号幂等做部分退款；支付侧按订单累计处理中+成功金额不得超过实付；
2. 节目服务 `POST /internal/programs/stock/ticket-release`，按 `operationId` 幂等释放该票库存与座位；
3. 释放该票的已确认限购额度；
4. 同一本地事务内调用 `OrderRefundService`（对应 `POST /internal/orders/refunds`，端点保留）写入退款台账，累计 `refunded_amount`/`refunded_ticket_count`，订单进入部分退款或已退款；
5. 同一事务内标记票已退款、退款任务成功，并追加 `TICKET_REFUNDED` 通知事件到 `d_trade_notification_outbox`。

支付已成功但后续步骤失败时票保持“退款中”，定时任务用同一请求号幂等重试，不会把已退的钱和仍可入场的票同时留下；
只有支付服务明确返回失败时才恢复票为可入场。手续费按开演时间计算：≥7 天 0%、48 小时（含）至 7 天 10%、不足 48 小时 30%，开演前 2 小时截止。

### 3.4 改签补差价与退差价

`POST /ticket/tickets/{ticketCode}/change` 只允许可入场且未改签过的票，在开演前 2 小时前办理；
同节目任意可售场次/票档都可改，不收取手续费：

1. 校验目标场次/票档可售并预检查限购额度；服务端按当前票价与目标票价重新计算 `price_diff=目标价-当前价`，不信任前端金额（`toCategoryId` 缺省时兼容旧客户端按同名同价匹配）；
2. 冻结票（可入场→改签处理中），写改签申请；节目服务按 `CHD-<changeNo>` 幂等锁目标库存/座位并迁移额度；
3. `price_diff>0`：创建独立 `CHANGE_DIFF` 支付单（`biz_type=CHANGE_DIFF`、`biz_no=changeNo`、`out_order_no=PC{changeNo}-{基因}`，默认沿用原订单渠道、允许切换），改签进入待补款，记录 `pay_bill_no`/`pay_expire_at`（默认 10 分钟）；补款支付回调/查单补偿只确认支付，不触发原订单 PAID 通知；
4. `price_diff==0`：直接完成换票；
5. `price_diff<0`：完成换票后创建改签退差请求（`refund_request_no` 末尾带订单基因），在独立子流程轮询/重试；改签成功不等待退差完成。

换票完成（补款成功或无需补款）时，同一本地事务替换票面场次/票档/座位、票面价格改为目标票价、改签次数 +1、改签成功，
写订单改签补款台账并追加 `TICKET_CHANGED` 通知事件；订单净实付 = 原实付 + 改签补款成功 - 改签退差成功，
退票上限/全部退完判定按净实付。退差成功写 `CHANGE_REFUND` 台账，不计入退票张数、不改变订单退款状态；
渠道明确失败记录告警线索，不自动重复退款以免双退。

补款超时由交易核心定时任务撤销改签：释放目标库存/座位、恢复原票为可入场、标记失败/已取消；
若迟到支付最终成功则自动创建退款并持久重试。支付状态通过轮询支付单推进，不新增支付通知表。
目标库存扣减后任一步失败会按重试/补偿策略恢复，已完成的幂等步骤可安全重试；退款中/改签中的票不能同时办理另一项售后。

### 3.5 实名核销

`POST /ticket/verify` 接收二维码内容或票码、观演人姓名与证件后 4 位：

- 角色要求 CHECKER 或 ADMIN；CHECKER 还必须命中启用的场次/节目授权（`programId=0` 或 `showTimeId=0` 表示不限定）；
- 二维码内容先用服务端密钥验签；核销窗口为开演前 2 小时至开演后 30 分钟；
- 校验票状态、姓名与证件后 4 位，用 `status=1 → 2` 条件更新保证并发只成功一次；
- 成功与失败都写 `d_ticket_verify_log`。

管理员可通过 `POST /ticket/verify/revoke` 撤销核销：必须在开演前且距原核销不超过 30 分钟，
写撤销审计日志，票恢复可入场；撤销不恢复限购额度。`GET /ticket/verify/records` 核销员只能看自己的记录。

### 3.6 通知事件与本地事务

通知不是交易链路的一步补偿：它只在出票、按票退款、改签、出票失败自动退款成功/最终失败的本地事务内向 `d_trade_notification_outbox`
追加事件，`NotificationOutboxRelayJob` 再异步发布到 RabbitMQ；通知中心按 `eventId` 幂等落站内信并按路由
生成邮件/短信投递任务。RabbitMQ 或渠道故障不回滚交易，事件在 broker 恢复后继续补发。
完整设计、队列拓扑、死信重放、管理审计、保留清理、投递韧性与 SSE 见
[ADR-0004](../adr/0004-notification-center.md) 和 [服务实现规格](02-service-spec.md) 第 10 节。

## 4. 对外与内部接口

### 用户接口（经网关 `/api/ticket/**`）

| 方法 | 路径 | 说明 |
|---|---|---|
| GET | `/ticket/tickets` | 我的电子票分页，可按状态筛选 |
| GET | `/ticket/tickets/{ticketCode}` | 电子票详情（仅票主） |
| GET | `/ticket/tickets/{ticketCode}/qrcode` | 签名二维码内容与 PNG Base64 |
| GET | `/ticket/tickets/{ticketCode}/refund-quote` | 当前时间点退票手续费试算 |
| POST | `/ticket/tickets/{ticketCode}/refund` | 申请按票退票 |
| GET | `/ticket/refunds/{refundNo}` | 查询自己的退款申请 |
| GET | `/ticket/tickets/{ticketCode}/change-options` | 同节目可改签场次/票档与票价差 |
| POST | `/ticket/tickets/{ticketCode}/change` | 提交改签（目标场次/票档/座位、可选补款渠道） |
| GET | `/ticket/changes/{changeNo}` | 查询自己的改签申请（待补款 payUrl/过期时间、退差状态） |

### 核销接口（CHECKER/ADMIN）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | `/ticket/verify` | 实名核销 |
| POST | `/ticket/verify/revoke` | 管理员撤销核销 |
| GET | `/ticket/verify/records` | 核销记录（核销员仅本人） |

### 管理端接口（ADMIN）

`/ticket/admin/purchase-rules`、`/ticket/admin/risk/rules`、`/ticket/admin/risk/blacklist`、
`/ticket/admin/risk/decisions`、`/ticket/admin/backfill`、`/ticket/admin/verifiers`；
用户角色管理 `/user/admin/users`、`/user/admin/users/{userId}/role`。

### 服务间内部接口（网关不暴露）

- `/internal/tickets/purchase-admissions`、`.../{orderNumber}/release`、`/internal/tickets/orders/{orderNumber}/issued`；
- 订单与票务内部接口（同进程本地调用为主，端点保留兼容）`/internal/orders/paid`、`/internal/orders/refunds`、`/internal/tickets/**`；
- 节目 `/internal/programs/stock/ticket-deduct`、`/internal/programs/stock/ticket-release`；
- 支付 `/internal/refunds`（`refundRequestNo` 非空为票级部分退款）与 `/internal/refunds/requests/{refundRequestNo}`。

## 5. 配置、一致性与限制

- 密钥环境变量：`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY` 均至少 32 字符，使用独立随机值；
- 状态与幂等：额度靠数据库条件更新/唯一键，电子票靠订单号幂等与 `(order_number, ticket_user_id)` 唯一兜底，
  退款/改签靠 `refund_no`/`change_no` 与节目库存 `operation_id` 幂等，重试可安全重复；
- 支持同节目任意可售场次/票档改签并多退少补差价，每票一次、开演前 2 小时截止；补款超时可撤销，迟到支付自动退款；
  不支持自助转赠（退票后重新购票）；
- 旧 `POST /api/pay/refunds` 仅 ADMIN 且只适用于无票历史订单，已出票订单会返回 `50003` 并提示走票务退票流程；
- 支付侧票级退款把支付单保持在已支付，订单状态由票务退款台账维护；旧整单退款仍回写订单并释放整单库存。
