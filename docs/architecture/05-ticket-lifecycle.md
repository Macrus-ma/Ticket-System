# 票务闭环：出票、票夹、退改与实名核销

> 对应服务：`ticket-ticket-service`（8088 / `ticket_ticket`）。
> 本文描述支付成功后的电子票生命周期，与 [服务实现规格](02-service-spec.md) 的分层约定配套使用。

## 1. 服务职责

`ticket-ticket-service` 负责订单支付成功之后的全部票务能力，不保存用户密码，也不直接改订单主表：

- 下单准入：风控规则/黑名单、图形验证码挑战、按账号与证件的实名限购额度预占；
- 出票：消费 `order-paid` Kafka 事件幂等生成电子票，定时补票兜底，出票超时自动整单退款；
- 票夹：电子票分页/详情、服务端签名二维码、退款试算；
- 按票退票：手续费规则、支付部分退款编排、释放库存/额度、写订单退款台账、失败重试；
- 同价改签：同节目/同票档名/同价格、每票一次、开演前 2 小时，扣新库存后放旧库存并迁移额度；
- 实名核销：核销员/管理员角色与场次授权、开演前 2 小时至开演后 30 分钟窗口、失败也审计；
- 管理端：限购覆盖、风控规则、黑名单、出票超时补票、核销员授权。

服务自己的库是 `ticket_ticket`，表结构见 [sql/08_ticket_ticket.sql](../../sql/08_ticket_ticket.sql)。
订单、支付、节目与用户仍由各自服务维护，跨服务只通过 Feign 和 Kafka 事件交互。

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
| `d_ticket_change` | 同价改签申请与重试任务，记录原/目标场次、票档、座位与失败原因 |

## 3. 关键流程

### 3.1 下单准入与额度

订单服务生成订单号后调用 `POST /internal/tickets/purchase-admissions`：

1. 读取用户注册时间、购票人证件哈希、设备/IP 与黑名单；
2. 按 `REJECT > CHALLENGE > ALLOW` 运行风控规则，挑战通过用户服务校验图形验证码；
3. 账号维度（默认每场 6 张）与证件维度（默认每场 1 张）在数据库条件更新中预占，超过上限返回 `40905`；
4. 同一订单号重复调用返回原结果，不重复占额度。

取消、超时关单或订单补偿调用释放接口，只释放仍处于 HELD 的占位；付费出票会确认占位。

### 3.2 支付成功出票与兜底

订单服务在 `markPaid` 同一事务里写 `d_order_paid_event` 发件箱，relay 任务投递 `order-paid`。
票务服务消费事件，按订单号幂等检查后逐票插入 `d_ticket`，并在同一事务确认额度占位。
若占位曾被过期回收，已支付订单仍会重新计入额度并强制确认（钱已经收了必须出票）。
票码是 16 位 Crockford Base32 随机串；二维码内容为 `TKT1.<票码>.<HMAC-SHA256>`，核销端先验签再查库。

定时巡检调用订单服务 `GET /internal/orders/paid`：

- 没有票且没有准入占位的历史/丢事件订单 → 幂等补票；
- 有准入占位且支付超过 15 分钟仍无票 → 自动发起整单退款（复用支付旧整单退款，由支付通知释放整单库存）；
- 管理端 `POST /ticket/admin/backfill` 可按支付时间起点人工补票，但不会给退款处理中/已成功订单补票。

### 3.3 按票退票

`POST /ticket/tickets/{ticketCode}/refund` 先试算手续费，冻结票（可入场→退款中）并写退款任务，再按顺序执行：

1. 支付服务 `POST /internal/refunds`，带 `refundRequestNo`，按请求号幂等做部分退款；支付侧按订单累计处理中+成功金额不得超过实付；
2. 节目服务 `POST /internal/programs/stock/ticket-release`，按 `operationId` 幂等释放该票库存与座位；
3. 释放该票的已确认限购额度；
4. 订单服务 `POST /internal/orders/refunds` 写入退款台账，累计 `refunded_amount`/`refunded_ticket_count`，订单进入部分退款或已退款；
5. 票标记已退款，退款任务成功。

支付已成功但后续步骤失败时票保持“退款中”，定时任务用同一请求号幂等重试，不会把已退的钱和仍可入场的票同时留下；
只有支付服务明确返回失败时才恢复票为可入场。手续费按开演时间计算：≥7 天 0%、48 小时（含）至 7 天 10%、不足 48 小时 30%，开演前 2 小时截止。

### 3.4 同价改签

`POST /ticket/tickets/{ticketCode}/change` 只允许可入场且未改签过的票，在开演前 2 小时前办理：

1. 校验同节目、同票档名、同价格且未停售的目标场次，并预检查目标场次限购额度；
2. 冻结票（可入场→改签处理中），写改签申请；
3. 节目服务按 `CHD-<changeNo>` 幂等扣目标库存并售出目标座位（有座票必须选一个目标座位）；
4. 迁移账号/证件额度到目标场次；
5. 按 `CHR-<changeNo>` 幂等释放原场次库存与座位；
6. 同一本地事务替换票面场次/票档/座位、改签次数 +1、改签申请成功。

改签票面只影响电子票；订单保留原始购买场次记录。目标库存扣减后任一步失败会退回目标库存并恢复票状态，
已完成的幂等步骤可安全重试；退款中/改签中的票不能同时办理另一项售后。

### 3.5 实名核销

`POST /ticket/verify` 接收二维码内容或票码、观演人姓名与证件后 4 位：

- 角色要求 CHECKER 或 ADMIN；CHECKER 还必须命中启用的场次/节目授权（`programId=0` 或 `showTimeId=0` 表示不限定）；
- 二维码内容先用服务端密钥验签；核销窗口为开演前 2 小时至开演后 30 分钟；
- 校验票状态、姓名与证件后 4 位，用 `status=1 → 2` 条件更新保证并发只成功一次；
- 成功与失败都写 `d_ticket_verify_log`。

管理员可通过 `POST /ticket/verify/revoke` 撤销核销：必须在开演前且距原核销不超过 30 分钟，
写撤销审计日志，票恢复可入场；撤销不恢复限购额度。`GET /ticket/verify/records` 核销员只能看自己的记录。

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
| GET | `/ticket/tickets/{ticketCode}/change-options` | 可改签目标场次（同票档名同价） |
| POST | `/ticket/tickets/{ticketCode}/change` | 同价改签 |
| GET | `/ticket/changes/{changeNo}` | 查询自己的改签申请 |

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
- 订单 `/internal/orders/paid`、`/internal/orders/refunds`；
- 节目 `/internal/programs/stock/ticket-deduct`、`/internal/programs/stock/ticket-release`；
- 支付 `/internal/refunds`（`refundRequestNo` 非空为票级部分退款）与 `/internal/refunds/requests/{refundRequestNo}`。

## 5. 配置、一致性与限制

- 密钥环境变量：`TICKET_ID_HMAC_KEY`、`TICKET_QR_SIGNING_KEY` 均至少 32 字符，使用独立随机值；
- 状态与幂等：额度靠数据库条件更新/唯一键，电子票靠订单号幂等与 `(order_number, ticket_user_id)` 唯一兜底，
  退款/改签靠 `refund_no`/`change_no` 与节目库存 `operation_id` 幂等，重试可安全重复；
- 只支持同票档名同价格改签，不支持补差价；不支持自助转赠（退票后重新购票）；
- 旧 `POST /api/pay/refunds` 仅 ADMIN 且只适用于无票历史订单，已出票订单会返回 `50003` 并提示走票务退票流程；
- 支付侧票级退款把支付单保持在已支付，订单状态由票务退款台账维护；旧整单退款仍回写订单并释放整单库存。
