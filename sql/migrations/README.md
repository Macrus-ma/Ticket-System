# 历史增量迁移脚本（仅作参考）

本目录保存的是 2026-12 旧版本（12 个部署单元、Kafka/Outbox、独立 `ticket_ticket` / `ticket_base_data` / `ticket_customize` 库）
的增量升级脚本。2026-12-19 架构收敛（见 [ADR-0003](../../docs/adr/0003-service-consolidation.md)）之后：

- 库布局已变化：`ticket_base_data` 并入 `ticket_user`，`ticket_ticket` 票务单表并入 `ticket_order_0`，`ticket_customize` 改名为 `ticket_admin`；
- `d_order_event` / `d_order_paid_event` 发件箱表与 Kafka 已移除；
- 全新安装请直接按顺序执行 `sql/01_ticket_user.sql` ~ `sql/08_ticket_notification.sql`；通知库由 `08` 创建。

已有数据库升级请按 [`docs/deployment.md`](../../docs/deployment.md) 的「已有部署更新」执行（本项目允许重建数据库）；
不要把 2026-12-19 之前的旧脚本直接套用到当前版本的库上，也不要混跑旧脚本与 `sql/single-db/`。
`20261219-notification-preference.sql` 与 `20261219-notification-audit.sql` 是通知中心后续新增的用户偏好表、
管理操作审计表增量脚本，已有 `d_notification` 的库可幂等执行。

`20261219-pay-alipay-query-sharded.sql` 与 `20261219-pay-alipay-query-single-db.sql` 是当前架构下支付宝查单补偿的
支付库增量脚本，分别用于分库分表和单库部署，为 `d_pay_bill` 增加 `next_query_time`、`query_count` 与 `idx_alipay_query`；
全新安装已由 `sql/04_ticket_pay.sql` / `sql/single-db/05_ticket_pay.sql` 直接包含，不需要再执行。

`20261220-pay-channel-reconcile-sharded.sql` 与 `20261220-pay-channel-reconcile-single-db.sql` 为支付库新增渠道对账批次/差异单表
（`d_pay_channel_reconcile_batch`、`d_pay_channel_reconcile_finding`），全新安装已包含；
分片部署需同步配置支付服务的 `single-tables` 两项映射。

`20261220-agent-knowledge.sql` 为 Agent 库新增知识库不可变版本/文档/片段表
（`d_knowledge_version`、`d_knowledge_document`、`d_knowledge_chunk`），全新安装已由 `sql/05_ticket_agent.sql` 包含。

`20261220-agent-feedback.sql` 为 Agent 库新增用户回答反馈表（`d_ai_feedback`），
全新安装已由 `sql/05_ticket_agent.sql` 包含。

`20261220-change-settlement-sharded.sql` 与 `20261220-change-settlement-single-db.sql` 为改签补差价/退差价增量：
支付单增加业务类型/业务单号，退款单增加业务类型/父退款请求号/聚合标记，订单增加改签补款/退差累计与退款台账类型，
改签表增加票价差/支付单号/退款状态等字段。脚本使用 `ALTER TABLE ... ADD COLUMN/ADD KEY`，**非幂等，只能执行一次**；
全新安装已由 `sql/03_ticket_trade.sql`、`sql/04_ticket_pay.sql` 及 `sql/single-db/` 对应脚本包含。

## 2026-12-22 已有演出和城市示例数据乱码

首页按钮正常，但演出名和城市乱码、海报都显示同一张幕布时，先核对 MySQL 中的原始文本。新建库会在每份初始化脚本开头指定 utf8mb4。已有数据卷不会自动重跑初始化，切勿为修复乱码重新执行建表脚本。

`20261222-program-utf8mb4.sql` 仅修复与原始演出、分组、分类、票档和地区示例值按 latin1 误读后的字节完全相同的字段，可重复执行。先备份，使用有两个库更新权限和临时表权限的账号在同一个 MySQL 会话执行。执行后刷新节目详情、票档与城市缓存，按默认配置重启节目服务可重建搜索索引。脚本不修复历史交易快照或自定义节目。
