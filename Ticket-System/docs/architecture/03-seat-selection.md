# 座位图选座设计（未售 / 锁定 / 已售三 Hash + 选座 Lua）

> 沿用参考实现的 `d_seat` 表、`programSeat.lua`（座位图读取）、`programDataCreateOrderResolution.lua`（选座扣减）、
> `OrderProgramDataResolution.lua`（支付/取消状态迁移）的业务语义。本项目在保留业务语义的前提下补齐了 CAS、幂等与对账。

## 1. 数据模型

### 1.1 `d_seat`（ticket_program 库）

| 字段 | 说明 |
|---|---|
| id | 雪花 ID（参考实现为 AUTO_INCREMENT，这里应用层生成，便于分片/迁移） |
| program_id / category_id | 节目、票档 |
| seat_no | 座位号，同时是 Redis Hash 的 field，格式 `{categoryId}-{排:03d}-{座:03d}` |
| row_no / col_no | 排号、座号 |
| area | 区域（取票档名称） |
| price | 座位单价（与票档价格冗余，下单以这里为准） |
| sell_status | 0 未售 / 1 锁定 / 2 已售 |
| order_number | 当前锁定或售出的订单号（幂等与归属校验） |
| version | 乐观锁版本 |

唯一索引 `uk_program_seat(program_id, seat_no)`；座位布局**懒生成**：第一次查座位图或选座下单时，
按票档 `total_stock` 生成固定布局（每排 20 座，末排可不足），批量写入 `d_seat` 并初始化 Redis。

### 1.2 `d_stock_log` 扩展

新增 `seat_mode`（NONE/SPECIFIC/AUTO）与 `seat_info`（逗号分隔座位号），
记录每次扣减/释放涉及的座位，取消/退款时据此回退 Redis 与 `d_seat`。

## 2. Redis 三 Hash

以节目 + 票档为维度，key 统一 `ticket:` 前缀，TTL 到开演时间：

| Key | 结构 | value |
|---|---|---|
| `ticket:seat:{programId}:{categoryId}:unsold` | Hash | `id|row|col|area|price` |
| `ticket:seat:{programId}:{categoryId}:locked` | Hash | `orderNumber|id|row|col|area|price` |
| `ticket:seat:{programId}:{categoryId}:sold` | Hash | `orderNumber|id|row|col|area|price` |
| `ticket:stock:{programId}` | Hash | field=categoryId，value=余票（与座位同步扣减） |

与原实现的差异：

1. field 从 `seat_id` 改为 `seat_no`，前端展示与排障更直观；
2. 锁定/已售 Hash 的 value 带订单号前缀，Lua 用前缀做 **CAS 归属校验**，避免原实现“乱序执行或重复回调破坏座位状态”；
3. 座位布局与 `d_seat` 同源，Redis 丢失后可从 DB 重建（`ensureLayout` 自动回填）。

## 3. Lua 脚本

### 3.1 `seat_deduct.lua`（选座扣减）

```
KEYS: unsold / locked / sold / stock(余票 Hash)
ARGV: orderNumber, categoryId, quantity, mode(SPECIFIC|AUTO), seatNoCsv
返回: { code, remainAfter, 实际锁定座位号CSV }
code: 0 成功 / -1 余票不足 / -2 座位不可用 / -4 余票 hash 不存在
```

流程：校验余票 → SPECIFIC 逐个校验未售且不在锁定/已售 Hash、去重、数量一致；
AUTO 从 unsold 中按座位号排序，优先选择**同排连续**座位，否则取前 N 个 →
`HINCRBY stock -quantity` → 每个座位 `HDEL unsold` + `HSET locked "order|info"`。
整个选择与扣减在一个 Lua 内完成，没有“读后写”窗口。

### 3.2 `seat_confirm.lua`（锁定 → 已售）

订单支付成功后调用：只迁移锁定 Hash 中 value 前缀等于本订单号的座位，`HSET sold`，返回迁移数量。

### 3.3 `seat_release.lua`（锁定/已售 → 未售）

取消、超时关单、退款共用：按订单号从 locked 或 sold 中回退座位到 unsold，
并 `HINCRBY stock +freed`；返回回补后的余票，`-1` 表示余票 Hash 已过期（靠 DB 对账兜底）。

## 4. 接口

### 4.1 公共接口

```
GET /api/program/programs/{programId}/seat-map?categoryId={categoryId}
→ Result<SeatMapDTO>{
    programId, categoryId, categoryName, price,
    rows, seatsPerRow, totalSeats, remainStock,
    seats:[{ id, seatNo, rowNo, colNo, area, price, status }]
  }
```

### 4.2 下单接口扩展

```json
POST /api/order/orders
{
  "programId": 1001,
  "categoryId": 2001,
  "quantity": 2,
  "ticketUserIds": [..],
  "clientToken": "幂等键",
  "seatMode": "SPECIFIC | AUTO | NONE",
  "seatNos": ["2001-001-001", "2001-001-002"]
}
```

- `SPECIFIC`：必须传 `seatNos` 且数量等于 `quantity`，座位必须全部未售；
- `AUTO`：不传 `seatNos`，服务端自动配座，返回的订单 `tickets[].seatInfo` 即实际座位；
- `NONE`：不选座，沿用票档库存扣减（与改造前行为一致）。

### 4.3 内部接口（ticket-api 契约）

```
POST /internal/programs/stock/deduct   # StockDeductRequest 增加 seatNos + seatMode
POST /internal/programs/stock/confirm  # 支付成功：锁定 -> 已售
POST /internal/programs/stock/release  # 取消/退款：座位回未售 + 余票回补
```

订单服务在 `markPaid` 成功后调用 `confirmSeats`，失败只记录日志（订单状态不回滚），
由节目服务对账/重试兜底；取消与退款复用原有 release 链路，节目服务根据 `d_stock_log.seat_info` 自动判断是否需要回退座位。

## 5. 状态机

```
                 下单 SPECIFIC/AUTO
未售(unsold) ───────────────────────► 锁定(locked) ──── 支付成功 ────► 已售(sold)
   ▲                                        │                              │
   └──────── 取消 / 超时（余票 +N） ─────────┘                              │
   └──────────────────── 退款（余票 +N） ──────────────────────────────────┘
```

每一步 Redis 与 DB 同步更新：

- 下单：Lua 锁座 + `UPDATE d_seat SET sell_status=1`（同一事务内）+ 余票 CAS 扣减 + 流水；
- 支付：Lua 锁→售 + `UPDATE d_seat SET sell_status=2`；
- 取消/退款：Lua 回退 + `UPDATE d_seat SET sell_status=0` + 余票回补 + 流水（`uk_order_type` 幂等）。

## 6. 一致性与幂等

1. **扣减幂等**：`ticket:stock:deduct:{orderNumber}` SETNX + `d_stock_log` 唯一索引；
2. **释放幂等**：先查释放流水；并发释放用 `release_{orderNumber}` SETNX 保护，避免余票重复回补；
3. **座位归属校验**：锁定/已售 Hash 的 value 带订单号前缀，Lua 只迁移当前订单的座位；
4. **失败补偿**：DB 事务失败时调用 `seat_release.lua` 把本次锁定的座位与余票恢复到操作前状态；
5. **缓存重建**：Redis 丢失后，座位图查询会从 `d_seat` 的 sell_status 重建三个 Hash；
6. **DB 对账**：`d_seat.sell_status`、`d_stock_log`、余票 Hash 三者可交叉核对，对账任务差异只告警不覆盖。

## 7. 与原实现的关键差异

| 原实现问题 | 本项目处理 |
|---|---|
| 三 Hash 的 value 同时冗余 sellStatus，迁移漏改即不一致 | 状态只由“在哪个 Hash”表达，value 只带归属与展示信息 |
| 状态迁移脚本无 CAS，重复/乱序回调可破坏状态 | 全部迁移校验 orderNumber 前缀，且 DB 用 `WHERE order_number=?` |
| 选座 Lua 的 type=2 多票档会覆盖结果 | 本项目一次下单只允许一个票档，Lua 只处理单票档，避免覆盖 |
| 座位布局依赖独立初始化任务 | 懒生成 + 唯一索引兜底并发，首次访问自动完成 |
| 退款只改支付单、不释放座位 | 退款回调链路会释放座位并回补余票 |

## 8. 验证

- 端到端脚本：`docs/seat-smoke-test.ps1`
- 覆盖用例：座位图懒生成（1000 座/50 排）→ 指定座位下单（座位变锁定）→ 重复锁定被拒绝（40900）→
  取消后座位回未售 → 自动配座下单 → Mock 支付后座位变已售 → 退款后座位全部未售、余票恢复 1000
- 实测结果：全部用例通过；`d_seat` 全部 0、Redis `unsold=1000 / locked=0 / sold=0`、余票 1000。
