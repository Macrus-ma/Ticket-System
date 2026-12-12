# 02 · 票务交易链路摘要（program / order / pay）

> 完整规格见 `docs/spec/02-ticket.md`；建表与种子见 `docs/spec/sql/{program,order,pay}.sql`。

## 1. 交易主链路
- 端口/应用：program **6086** `ticket-program-service`；order **8081** `...-order-service`；pay **6087** `...-pay-service`。均无 context-path，网关 `/ticket/{svc}/**` + StripPrefix=2，因此对外 URL 形如 `/ticket/order/order/pay`（服务名 + 控制器前缀重复）。
- 链路是同步 RPC 链：**program（Redis 扣库存）→ Feign/Kafka → order（落订单）→ Feign → pay（支付单 → 支付宝）**，无事务消息/TCC/Saga/对账补偿。
- 列表与详情：列表优先 ES（`ticket-program` 索引），空结果回退 DB；详情 = Caffeine → Redis → DB，读锁 + 双检 + 布隆过滤器。座位图由一段 Lua 一次取 3 个 hash 保证快照一致。
- 下单后立即发 **10 分钟**延迟关单消息；支付成功后发 **1 秒**延迟消息把 DB 座位/余票追平。

## 2. 库存方案（最重要）
- 唯一事实来源是 **Redis**，4 类 key（前缀 `ticket-`）：余票 hash `ticket-d_program_ticket_remain_number_hash_resolution_{pid}_{cat}`、未售/锁定/已售 3 个座位 hash `..._seat_{no_sold|lock|sold}_resolution_hash_{pid}_{cat}`；TTL = 距开演秒数，读时从 DB 懒加载回填。
- 下单四版本：V1（节目级分布式锁 + 读后写）、V2（按票档多把本地锁+Redisson 锁 + 读后写）、**V3**（Lua 原子扣减 + 同步 Feign 落单）、**V4 = 最终采用**（同 V3 + Kafka 异步落单 + 消费端 5 秒延迟判废单回滚）。
- 原子脚本 `programDataCreateOrderResolution.lua`：type=1 指定座位（余票校验→座位 hash 命中/sellStatus 校验→累计价校验→HINCRBY 余票 -N→HDEL 未售→HMSET 锁定→返回座位）；type=2 自动配座（HVALS 未售→同排连续匹配）；错误码 40001/40002/40003/40004/40008/40010/40011。
- 状态迁移脚本 `OrderProgramDataResolution.lua`：PAY/CANCEL 均从锁定 hash 摘除，PAY→已售 hash、CANCEL→未售 hash；**仅 CANCEL 回补余票**（下单已扣）。脚本无 CAS，乱序可破坏状态。
- 一致性：DB 由 1 秒延迟队列异步更新（`d_seat.sell_status`、`remain_number`），消息丢失即永久不一致；每日 23:00 全量重置兜底（演示逻辑）。
- 已知缺陷：V1/V2 读后写有超卖窗口；type=2 多票档时后一票档覆盖前一票档结果；`@RepeatExecuteLimit` 默认 `durationTime=0` 只互斥不写幂等标记 ⇒ **重复下单风险**（无 clientToken，仅靠 order_number 唯一索引，而订单号每请求新生成）。

## 3. 订单状态机（实际代码行为）
- 枚举：1 未支付 `NO_PAY`、2 已取消 `CANCEL`、3 已支付 `PAY`、4 已退单 `REFUND`；支付单 `d_pay_bill.pay_bill_status` 同值但独立维护。
- 合法：1→2（用户取消/延迟队列超时）、1→3（支付宝回调 / 前端轮询 `pay/check`）、2→4（"已取消却收到钱"→ 调 pay 退款成功后置 4）。
- 缺失：**3→4 没有代码路径**（`/pay/refund` 只改支付单，不回写订单、不释放座位）；`REFUND` 直接 update，绕过 `checkOrderStatus`；状态非法用抛异常 + catch warn 处理。
- 超时关单：Redisson `RDelayedQueue`（topic `ticket-d_delay_order_cancel_topic`，4 个隔离分区），无 ACK/重试/DLQ，Redis 丢数据即库存永久锁定。

## 4. 支付
- 支付单 `d_pay_bill`（唯一 out_order_no；pay_number/trade_number 字段存在但从不写入）；退款单 `d_refund_bill`（唯一 out_order_no ⇒ 只能退一次）。
- 支付：`/pay/common/pay` → 支付宝电脑网站支付（`FAST_INSTANT_TRADE_PAY`），参数 orderNumber/price/subject/notifyUrl/returnUrl。
- 回调：order `/order/alipay/notify`（订单号 Redisson 锁）→ 已取消则补偿退款 → pay `/pay/notify`（RSA2 验签 + 金额/seller_id/app_id/trade_status 校验 + pay_bill 状态短路幂等）→ 订单 1→3 + Redis 座位→已售 + 1s 延迟同步 DB。
- 退款：仅 pay `/pay/refund`（查单→状态校验→金额校验→支付宝退款→pay_bill=4 + refund_bill），无分布式锁/幂等键。
- 对账：**没有批量对账/定时补偿**，只有单笔 `trade/check` 主动查询与前端 `order/pay/check` 轮询。

## 5. 关键表（逻辑 → 物理）
- program：`d_program`(id 分片) / `d_program_group`(id) / `d_program_show_time`(program_id，1:1) / `d_ticket_category`(program_id，价格+总/余量) / `d_seat`(program_id，AUTO_INCREMENT id，sell_status) / `d_program_category`(广播表)；均 2 库 × 2 表，INLINE 取模。
- order：`d_order` / `d_order_ticket_user`，2 库 × 4 表，complex(order_number,user_id)；库用"低 2 位基因 + String.hashCode & 1"，表用 `order_number & 3`；订单号 `getOrderNumber(userId,4)` 低 2 位即表号；两表为绑定表。
- pay：`d_pay_bill` / `d_refund_bill`，2 库 × 2 表，按 `out_order_no` 字符串 hashCode 取模（与 order 的分片语义完全不同）。
- 关系：program 1:1 show_time、N:1 group、N:1 category、1:N ticket_category、1:N seat（seat 同时属某票档）；order 1:N order_ticket_user（每票一行，含 seat_id/seat_info 快照）；pay_bill 1:1 refund_bill（pay_bill_id）。

## 6. 重写要点（详见主文档 §12）
1. 库存单一权威（DB 行级乐观锁 + Redis 预扣记录可对账），禁止"DB 异步追平 + 缓存回填"。
2. 下单引入客户端幂等键 `clientToken`（Redis SETNX + DB 唯一索引），删除四版本端点，只留一份扣减实现。
3. 状态机显式化 + CAS 更新；退款必须回写订单并释放库存；补"用户退票"接口。
4. 延迟消息改可靠方案（outbox/延迟表 + 重试）并可观测。
5. 分片键与查询模式对齐（列表/搜索走 ES/宽表，DB 按 program_id 聚簇）；订单号分片函数版本化。
6. 统一 path 规范（去掉 `/ticket/{svc}` 双前缀）、交易接口强制登录态（现在 userId 从请求体取，可伪造）。
7. 清理演示逻辑（每日清空订单/重置库存/重建 ES）、明文密钥（DB 口令、支付宝私钥、jasypt key）、日志脱敏。
