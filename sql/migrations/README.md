# 历史增量迁移脚本（仅作参考）

本目录保存的是 2026-12 旧版本（12 个部署单元、Kafka/Outbox、独立 `ticket_ticket` / `ticket_base_data` / `ticket_customize` 库）
的增量升级脚本。2026-12-19 架构收敛（见 [ADR-0003](../../docs/adr/0003-service-consolidation.md)）之后：

- 库布局已变化：`ticket_base_data` 并入 `ticket_user`，`ticket_ticket` 票务单表并入 `ticket_order_0`，`ticket_customize` 改名为 `ticket_admin`；
- `d_order_event` / `d_order_paid_event` 发件箱表与 Kafka 已移除；
- 全新安装请直接按顺序执行 `sql/01_ticket_user.sql` ~ `sql/07_grants.sql`。

已有数据库升级请按 [`docs/deployment.md`](../../docs/deployment.md) 的「已有部署更新」执行（本项目允许重建数据库）；
不要把这里的脚本直接套用到当前版本的库上，也不要混跑这里的脚本与 `sql/single-db/`。
