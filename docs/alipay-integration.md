# 支付宝沙箱接入、查单补偿与渠道对账

> 状态：已实现电脑网站支付（`alipay.trade.page.pay`）、交易查询、退款、退款查询、异步回调、支付查单补偿、
> 渠道侧对账（T+1 交易账单优先、逐笔查询降级、只报告不自动修复）；
> 默认关闭，公钥模式 RSA2，自实现协议客户端（JDK 密码学 + Spring RestClient，不引入官方 SDK）。
> 离线测试已覆盖；真实沙箱冒烟需要你提供沙箱应用凭据与可公网访问的 `notify_url`。

## 1. 配置

密钥只走环境变量，**不要**写进受 Git 跟踪的文件、Nacos 配置或前端。

| 变量 | 说明 |
|---|---|
| `PAY_DEFAULT_CHANNEL` | 默认支付渠道；开启支付宝时设为 `ALIPAY`，保留 `MOCK` 则只走 Mock |
| `PAY_ALIPAY_ENABLED` | `true` 才注册支付宝渠道和回调 Controller；默认 `false` |
| `ALIPAY_APP_ID` | 支付宝开放平台应用 appId（沙箱应用） |
| `ALIPAY_PRIVATE_KEY` | 应用私钥，PKCS8 Base64；可带或不带 PEM 头尾（BEGIN/END 包裹） |
| `ALIPAY_PUBLIC_KEY` | 支付宝公钥，X509 Base64；可带或不带 PEM 头尾（BEGIN/END 包裹） |
| `ALIPAY_GATEWAY_URL` | 默认沙箱网关 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`；生产改为 `https://openapi.alipay.com/gateway.do` |
| `ALIPAY_NOTIFY_URL` | 异步通知地址，必须支付宝公网可达，例如 `https://你的域名/api/pay/callback/alipay` |
| `ALIPAY_RETURN_URL` | 同步跳回地址，默认 `http://localhost:5173/orders?paymentReturn=1` |
| `ALIPAY_PRODUCT_CODE` | 默认 `FAST_INSTANT_TRADE_PAY`（电脑网站支付） |
| `ALIPAY_QUERY_*` | 查单补偿调参：`INTERVAL_MS=60000`、`INITIAL_DELAY_MS=60000`、`MIN_AGE_MINUTES=2`、`MAX_AGE_HOURS=24`、`BATCH_SIZE=100`、`BASE_BACKOFF_MINUTES=1`、`MAX_BACKOFF_MINUTES=30` |
| `ALIPAY_BILL_MAX_BYTES` | 日账单压缩包大小上限，默认 `20971520`（20MB） |
| `PAY_CHANNEL_RECONCILE_ENABLED` | 是否启用每日渠道对账任务，默认 `true`（支付宝渠道未开启时任务自动跳过） |
| `PAY_CHANNEL_RECONCILE_CHANNEL` | 定时对账渠道，默认 `ALIPAY` |
| `PAY_CHANNEL_RECONCILE_CRON` | 定时 cron，默认 `0 20 2 * * *`（每日 02:20 对前一自然日） |
| `PAY_CHANNEL_RECONCILE_MAX_SCAN` | 单次扫描本地支付单/退款单上限，默认 `5000`；达到上限批次标记 `PARTIAL` |
| `PAY_CHANNEL_RECONCILE_MAX_WINDOW_DAYS` | 手动窗口最多跨越自然日数，默认 `7` |

`docker/.env.example`、`docker/nacos/config/ticket-pay-service.yml` 和 `docker/docker-compose.yml` 已包含对应占位配置；
本地直接启动服务时也可以在 shell 里导出这些环境变量。

## 2. 接入步骤

1. 在[支付宝开放平台沙箱](https://open.alipay.com/develop/sandbox/app)创建应用，使用密钥工具生成 RSA2 密钥对：
   应用私钥（PKCS8）填 `ALIPAY_PRIVATE_KEY`，支付宝公钥填 `ALIPAY_PUBLIC_KEY`，appId 填 `ALIPAY_APP_ID`。
2. 若在本地联调，用内网穿透把网关的 `POST /api/pay/callback/alipay` 暴露为公网 HTTPS 地址，填到 `ALIPAY_NOTIFY_URL`。
   网关已在 `JwtAuthGlobalFilter` 中把该路径加入公开 POST 白名单，但不会绕过验签。
3. 设置 `PAY_ALIPAY_ENABLED=true`、`PAY_DEFAULT_CHANNEL=ALIPAY` 启动支付服务，确认日志没有“缺少配置/私钥解析失败”等启动错误。
4. 前端下单后点击支付，`POST /api/order/orders/{orderNumber}/pay` 会返回带签名的支付宝收银台 URL（`payUrl`），
   新窗口打开完成沙箱买家支付；支付完成后 `return_url` 跳到 `/orders?paymentReturn=1`，订单页自动短轮询刷新。
5. 管理端查看支付单状态，或调用 `GET /api/pay/payments/orders/{orderNumber}` 核对支付状态与 `tradeNumber`。

## 3. 关键流程

### 3.1 创建支付（page.pay）

- `PaymentServiceImpl.createForUser`（对外）和 `createPayment`（订单服务内部创建）都会调用渠道 `create(bill)` 现取 `payUrl`；
  支付宝渠道返回网关地址 + 已签名参数（`app_id/method/sign_type/timestamp/biz_content/notify_url/return_url/sign`）。
- `biz_content` 包含 `out_trade_no=P+订单号`、`product_code=FAST_INSTANT_TRADE_PAY`、`total_amount`（两位小数）、`subject`。
- 应用私钥签名，签名内容为剔除 `sign` 与空值后按 key 字典序拼接的字符串，SHA256withRSA + Base64。

### 3.2 异步回调

- 入口：`POST /api/pay/callback/alipay`（`AlipayCallbackController`，表单参数）。
- 校验顺序：表单参数 RSA2 验签 → `app_id` 匹配 → `out_trade_no` 与支付单匹配 → `trade_no`/`trade_status` 非空 →
  `total_amount` 与回调参数、本地支付单金额一致。
- 仅 `TRADE_SUCCESS`/`TRADE_FINISHED` 会推进状态；其他已验签状态（如 `WAIT_BUYER_PAY`）确认收到但不改状态。
- `RefundPersistenceService.confirmPayment` 用 `UPDATE ... WHERE status=1` CAS 支付单 1→3，并落 `d_pay_order_notification(PAID)`；
  重复通知幂等，通知任务按 `(orderNumber, PAID)` 幂等认领后调用交易核心 `markPaid`。
- 处理成功返回纯文本 `success`，验签/校验失败或暂不可处理返回 `failure` 让支付宝重投；不会把异常抛给全局处理器返回 JSON。

### 3.3 主动查单补偿

- `AlipayQueryCompensationJob` 每 60 秒扫描创建时间在 2 分钟～24 小时之间、`channel=ALIPAY`、`status=NO_PAY` 的支付单。
- 查单前用 `next_query_time` 租约 CAS 认领（30 秒租约，多实例只有一个能查同一单）。
- `alipay.trade.query` 结果：`TRADE_SUCCESS/TRADE_FINISHED` → 核对 `total_amount` 与本地金额一致后调用
  `confirmPayment` 并立即投递 `PAID` 通知；`WAIT_BUYER_PAY` 继续退避；`TRADE_CLOSED` 或金额不一致停止后续查询并记录日志/告警线索。
- 查询失败按 1/2/4/8…分钟指数退避（上限 30 分钟，可配）；超过 24 小时窗口后不再扫描。
- 数据库新增列 `d_pay_bill.next_query_time`、`d_pay_bill.query_count` 与索引 `idx_alipay_query`：
  - 新库：`sql/04_ticket_pay.sql`（分片）或 `sql/single-db/05_ticket_pay.sql`（单库）已包含；
  - 已有库升级：`sql/migrations/20261219-pay-alipay-query-sharded.sql` 或 `20261219-pay-alipay-query-single-db.sql`。

### 3.4 退款

- `alipay.trade.refund`：`refund_amount` 两位小数、`out_request_no=退款单号`，`code=10000` 视为受理成功；
  `code=20000/20001` 视为结果未确认抛异常，由现有退款重试继续查询，不会误标失败。
- `alipay.trade.fastpay.refund.query`：返回 `refund_status=REFUND_SUCCESS` → `SUCCEEDED`；未返回该字段 → `NOT_FOUND`，
  沿用现有“先查后退”重试流程；网络/系统异常抛异常保留处理中，业务拒绝按现有退款流程标记失败。
- 退款仍由 `RefundServiceImpl` 的持久重试驱动，不新增独立退款补偿任务。

### 3.5 渠道侧对账

- 位置：支付服务新增对账批次 `d_pay_channel_reconcile_batch`、差异明细 `d_pay_channel_reconcile_finding`
  （均为单表，放在 `ds_0`）；主对账**只报告，不自动修改支付/退款状态**，由管理员人工处理。
- 定时任务：`ChannelReconcileJob` 默认每日 02:20 对前一自然日执行，Redis 锁防多实例重复执行；
  `POST /api/pay/admin/reconcile` 可由 ADMIN 手动指定 `channel`/`from`/`to`（`from < to`，默认前一自然日）。
- 日账单优先：调用 `alipay.data.dataservice.bill.downloadurl.query`（`bill_type=trade`）获取临时下载地址，
  立即下载 zip；按 GBK 解压并解析“业务明细.csv”，跳过 `#` 注释行与汇总文件，按表头名称定位字段。
  账单不可用（沙箱/未生成/无明细/下载或解析失败）时降级为逐笔 `trade.query` / `refund.query`，
  批次 `source=BILL_FALLBACK`；没有账单能力的渠道（如本地 Mock）为 `QUERY_ONLY`。
- 比对口径：本地按窗口扫描该渠道全部状态的支付单与退款单；账单支付/退款流水按商户订单号、
  退款请求号匹配。差异类型：
  `CHANNEL_PAID_LOCAL_NOT_PAID`、`LOCAL_PAID_CHANNEL_NOT_FOUND`、`PAY_AMOUNT_MISMATCH`、
  `PAY_STATUS_MISMATCH`、`CHANNEL_ONLY_PAYMENT`、`LOCAL_REFUND_SUCCESS_CHANNEL_NOT_SUCCESS`、
  `CHANNEL_REFUND_SUCCESS_LOCAL_NOT_SUCCESS`、`REFUND_AMOUNT_MISMATCH`、`CHANNEL_ONLY_REFUND`、`UNKNOWN`。
- 跨窗口防误报：本地成功单若不在日账单中，会再调用逐笔查询确认（处理跨日支付/退款）；
  查询异常或结果未知记为 `UNKNOWN` 并使批次标记 `PARTIAL`，不静默跳过。
- 查询接口：`GET /api/pay/admin/reconcile/batches?limit=50`、`GET /api/pay/admin/reconcile/batches/{batchNo}`；
  前端只读运维页：`/admin/pay-reconcile`（管理员可见）。
- Mock 渠道补齐 `query` / `queryRefundDetail`（本地状态回显），可用于本地对账与降级路径测试。

## 4. 离线验证

自签 RSA 密钥对 + 本地 HTTP 桩模拟支付宝网关，不访问真实支付宝：

```powershell
mvn -B -ntp -pl ticket-services/ticket-pay-service -am `
  "-Dtest=AlipayProtocolTest,AlipayBillParserTest,ChannelReconcileServiceImplTest,MockPaymentChannelTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

覆盖点：`page.pay` 参数与签名、请求签名校验、响应验签（错误公钥拒绝）、回调验签/`app_id`/金额篡改拒绝、
`trade.query`（PAID/NOT_FOUND/CLOSED）、`trade.refund`、`refund.query`（成功/未找到/金额）、
账单下载地址验签、GBK 业务明细解析、日账单与逐笔降级差异分类、Mock 查单/退款查询；
全栈用例 `PayReconcileIT` 验证分片下的对账批次/差异落库与 ADMIN 接口。

## 5. 真实沙箱冒烟（凭据到位后）

1. 配置上述环境变量并启动支付服务 + 网关 + 前端，确认 `PAY_DEFAULT_CHANNEL=ALIPAY`、`PAY_ALIPAY_ENABLED=true`。
2. 下单后发起支付，记录 `payUrl` 和 `outOrderNo`；在沙箱收银台用沙箱买家账号付款。
3. 观察支付服务日志：应出现支付宝回调、验签成功、支付单 CAS 成功；MySQL `d_pay_order_notification` 的 PAID 通知被消费。
4. 如未收到回调或回调延迟，等待下一轮查单补偿（默认 60 秒），确认 `ticket_pay.d_pay_bill.next_query_time` 递进、
   最终支付单变为 PAID、订单变为已支付。
5. 管理端发起一笔退款，核对 `d_refund_bill` 成功且支付宝沙箱交易可查到退款。
6. 若本地无公网回调，可使用内网穿透把 `/api/pay/callback/alipay` 暴露后重新测试；`return_url` 只影响同步跳回，不影响结果。
7. 渠道对账冒烟：以 ADMIN 调用 `POST /api/pay/admin/reconcile`，body 可传
   `{"channel":"ALIPAY","from":"2026-12-19T00:00:00","to":"2026-12-20T00:00:00"}`。
   沙箱通常没有可下载的日账单，预期批次会自动降级为 `source=BILL_FALLBACK` 并逐笔查询；
   再用 `GET /api/pay/admin/reconcile/batches` 查看批次、在 `/admin/pay-reconcile` 页面查看差异。

## 6. 限制与后续

- 只支持公钥模式 RSA2 与电脑网站支付；不包含证书模式、扫码支付、手机 App 支付。
- 渠道对账只处理支付宝 `trade` 交易账单的支付/退款明细，不处理资金账单（`signcustomer`）、营销账单或结算到卡批次；
  日账单只包含渠道成功流水，本地成功但账单无记录时会再查单确认。主对账不自动补单、不改状态。
- 回调验签校验应用、订单与金额；未额外校验 `seller_id`（可后续按商户需求加）。
- 查单补偿只处理 `NO_PAY` 单，且金额不一致时停止自动确认，宁可人工核对也不误确认。
- 生产使用前请把密钥切到 Vault/KMS/密钥管理，开启 HTTPS 回调并核对支付宝生产网关。
