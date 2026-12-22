# 场次、库存与座位

| 数据 | 归属与约束 |
|---|---|
| 场次 | `d_program_show_time` 归属节目，校验开演时间与销售状态 |
| 票档 | `d_ticket_category.show_time_id` 区分同名票档和余票 |
| 座位 | `(show_time_id, seat_no)` 唯一，每个场次可以独立销售同编号座位 |
| 订单 | `d_order` 保存 `show_time_id` 和开演时间快照 |

购票页切换场次后重新读取票档和座位，并清空旧座位选择。查询票档和座位图分别使用
`GET /api/program/programs/{id}/categories?showTimeId=...` 和
`GET /api/program/programs/{id}/seat-map?showTimeId=...&categoryId=...`。
下单在原请求中增加 `showTimeId`。旧客户端省略该字段时，选座和下单只在唯一可售场次下自动选择。
通过管理端的新增场次接口提交 `categories`，可随场次初始化独立票档。

## 状态与事务

`NONE` 只扣票档，`SPECIFIC` 验证指定座位，`AUTO` 优先选择同排连续座位。
节目服务以订单号锁定预占记录，在同一 MySQL 事务更新余票、锁定座位、写入扣减流水和缓存任务。
支付确认只把该订单的锁定座位转为已售。释放取原扣减流水的票档和数量，释放已锁或已售座位，
并保留已释放状态以拒绝迟到的扣减。普通订单、批量扣减和票级库存分别由 StockDbService、StockBatchDeductionServiceImpl、TicketStockTransaction 执行：订单行锁（`d_stock_reservation`）、
票档条件更新（`d_ticket_category`）、座位条件更新（`d_seat`）、幂等流水（`d_stock_log`）；
节目服务保留 Redis 座位视图和兼容余票哈希。交易服务使用独立的短时预占键，不改这两种缓存。

## 指定座位的并发预占

交易服务默认开启 `ticket.order.seat-hold-enabled` 和 `ticket.order.seat-precheck-enabled`，仅 `SPECIFIC` 参与。关闭前者会同时停用预检查，单独关闭后者保留原子预占。开关在交易服务启动时读取。

1. 按用户与幂等键查历史订单号，命中才加载完整订单。已有订单仍校验请求指纹，兼容没有请求记录的历史订单。
2. 通过一次 Redis `EXISTS` 查询所选座位键，任一已占用时直接登记 `FAILED/40900`，省去一次状态更新和购票人远程调用。占用优先于购票人校验，因此座位忙时，即便购票人无效也先返回冲突。Redis 访问异常时继续原登记流程。
3. 请求表唯一键冲突时，忽略本次预检查结果，按已登记记录校验指纹、重放或恢复。已失败的请求不会因 Redis 键到期自动成功，重新选座需发起新的购票请求。
4. 未冲突的请求先登记，再经内部 `POST /internal/ticket-users/batch` 查询。用户服务按 `userId` 和 1 到 6 个不重复的 `ticketUserIds` 过滤后解密，按入参顺序返回。交易服务核对数量、归属与顺序，恢复路径继续核对实名额度快照。部署顺序为先用户服务、后交易服务，回滚顺序相反。Agent 使用的列表接口保留。
5. 通过购票人校验后进入 Lua 原子预占，避免只读检查与实际写入之间的并发竞争。MySQL 中的库存、座位条件更新和订单号幂等仍是最终保障。

- 同一票档的座位键使用相同的 Redis Cluster 哈希标签。Lua 先检查本次所有座位，再一次性写入，持有者为订单号。其他订单已占用时返回冲突（40900），用户可重新选座。同订单重复申请不会刷新有效期。
- 准入抛错或库存调用结束后按订单号释放。进程异常退出时键在 15 秒后过期。已过期的旧请求不能删除新持有者的键。若租约提前过期、Redis 不可用或恢复任务直接进入库存服务，仍由 MySQL 订单幂等与座位条件更新阻止重复扣减。
- 通过 `ticket.order.seat.hold` 的 `busy`、`fallback`、`release_error` 区分同座冲突、Redis 故障回退和释放异常。关闭开关并重启交易服务即可恢复原链路，旧键会自动过期。

座位视图缓存键为 `ticket:seat:view:{showTimeId}:{categoryId}`。缓存任务用版本控制更新顺序，
过期或 Redis 不可用时读取数据库，出票与可售判断以数据库事务为准。
交付验证见 [故障演练](../chaos.md)，增量升级见 [部署手册](../deployment.md)。
