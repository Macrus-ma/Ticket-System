# ADR-0006：支付渠道支付宝沙箱接入与查单补偿

- 状态：已采纳（2026-12-19）
- 范围：`ticket-pay-service`

## 背景

支付服务原先只有 Mock 渠道，真实支付边界缺失：无法验证回调验签、渠道交易号、退款结果与回调丢失补偿。
项目同时要求不引入重量级外部 SDK、离线可测试、默认配置不影响本地 Mock 演示，且密钥不能写入 Git/Nacos。

## 决策

1. **自实现最小协议客户端**（`AlipayClient` + `AlipaySignature`）
   - JDK `SHA256withRSA` + `RestClient`，不引入官方 SDK；
   - 公钥模式 RSA2；应用私钥要求 PKCS8 Base64，支付宝公钥 X509 Base64（允许 PEM 头尾）；
   - 只实现项目用到的 `alipay.trade.page.pay`、`alipay.trade.query`、`alipay.trade.refund`、
     `alipay.trade.fastpay.refund.query`；
   - 请求按支付宝规则（剔除 sign/空值、key 字典序拼接）签名；回调同样验签；
     响应使用响应节点原始 JSON 文本验签（不重新序列化），传输失败/缺签名/验签失败一律抛 `AlipayException`。

2. **渠道开关与接入**
   - `AlipayPaymentChannel` 仅在 `ticket.pay.alipay.enabled=true` 时注册；默认 `false`，Mock 渠道与 Mock 回调仍只在
     `local`/`test` profile 参与；
   - 开启后缺少 appId/私钥/公钥/网关/回调地址在启动阶段明确失败，不在运行期静默降级；
   - 支付链接不落库：`PaymentService.payUrl(bill)` 每次为 `NO_PAY` 单现取签名 URL；订单服务内部创建支付单的路径
     与外部 `/pay/payments` 都返回真实 `payUrl`；前端新窗口打开收银台，`return_url` 回前端订单页后自动短轮询；
   - 默认沙箱网关 `https://openapi-sandbox.dl.alipaydev.com/gateway.do`，生产通过 `ALIPAY_GATEWAY_URL` 覆盖。

3. **异步回调**
   - `POST /pay/callback/alipay`（网关公开 POST 白名单）；
   - 表单参数验签 → appId/out_trade_no/trade_no/trade_status 校验 → total_amount 与回调参数及本地支付单金额一致；
   - 只有 `TRADE_SUCCESS`/`TRADE_FINISHED` 推进支付；其他已验签状态确认收到但不改状态；
   - 复用 `RefundPersistenceService.confirmPayment` 的 CAS（1→3）与 `d_pay_order_notification`，重复通知幂等；
   - 成功返回纯文本 `success`、失败返回 `failure`，不经过全局异常处理器返回 JSON。

4. **支付查单补偿**
   - 新增 `AlipayQueryCompensationJob`，每 60 秒扫描创建 2 分钟~24 小时、`channel=ALIPAY`、`status=NO_PAY` 的支付单
     （每批 100，均可配）；
   - 新增列 `next_query_time`（查询租约/退避时间）、`query_count` 与索引 `idx_alipay_query`，配套新库脚本与升级迁移；
   - 查询前用 `next_query_time` 条件更新认领（30 秒租约），多实例只有一个执行；
   - `TRADE_SUCCESS/TRADE_FINISHED` 且金额一致 → `confirmPayment` + 立即投递 PAID 通知；
     `TRADE_CLOSED` 或金额不一致 → 停止查询并告警/记录日志；其余结果按 1/2/4…分钟指数退避（上限 30 分钟）；
   - 退款不新增任务，继续复用现有“先查后退”的持久重试。

5. **退款查询语义**
   - `alipay.trade.fastpay.refund.query` 返回 `refund_status=REFUND_SUCCESS` → `SUCCEEDED`；
     未返回该字段 → `NOT_FOUND`（交由重试发起幂等退款）；系统错误抛异常保留处理中；业务失败返回 `NOT_FOUND` 由退款接口裁决。

## 后果与限制

- **收益**：项目具备真实外部支付边界；验签/金额/幂等/退款/补偿可用离线测试证明；密钥不落仓库与配置中心。
- **成本**：需维护支付宝协议细节与密钥格式约束；需为已有部署执行数据库迁移。
- **限制**：仅电脑网站支付 + 公钥模式；不支持证书模式、扫码/App 支付、日终账单下载对账；
  回调未额外校验 `seller_id`；真实沙箱冒烟需要应用凭据与公网可达的 `notify_url`。
