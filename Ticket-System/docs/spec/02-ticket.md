# 02 · 票务系统交易链路技术规格：节目 / 订单 / 支付

> 范围：`ticket-program-service`、`ticket-order-service`、`ticket-pay-service` 及其 client、公共框架、SQL。
> 所有结论均给出证据文件路径（相对项目根目录）。
> 术语约定：**program** = 节目服务，**order** = 订单服务，**pay** = 支付服务；`前缀` 指 `prefix.distinction.name`，默认 `ticket`。

---

## 0. 一页结论（先看这里）

1. **交易主链路是"三段式 RPC 链"**：前端 → program（Redis 原子扣库存）→ Feign/Kafka → order（落订单）→ Feign → pay（落支付单、调支付宝）。program 同时承担"库存中心"职责，order 只做订单持久化与状态流转，pay 只做渠道适配。**没有事务性消息、没有 TCC/Saga、没有对账补偿任务**。
2. **下单有 4 个版本并存**（`/program/order/create/v1..v4`），区别只在"加什么锁 / 库存怎么扣 / 订单怎么落库"；**最终形态是 V4**：本地锁 + Redis Lua 原子扣减 + Kafka 异步落单 + 10 分钟延迟关单。V1/V2 的"读后写"扣减脚本仍然保留在代码里（存在超卖窗口），必须视为**历史遗留，不要复用**。
3. **库存权威在 Redis**，`余票 hash + 未售/锁定/已售 3 个座位 hash` 组成状态机；DB 的 `d_seat.sell_status`、`d_ticket_category.remain_number` 由**支付成功后 1 秒延迟队列**异步追平，因此 DB 允许短暂落后。
4. **幂等是薄弱环节**：`@RepeatExecuteLimit` 默认 `durationTime=0`，只做"执行期互斥"，**不构成幂等窗口**；下单真正兜底只有 `d_order.order_number` 唯一索引，而订单号每请求新生成 ⇒ 用户网络重试会重复下单。
5. **支付回调双端幂等**：order 侧 Redisson 订单号锁 + `order_status` 判断（异常吞掉），pay 侧 `pay_bill_status` 状态短路（已支付/已取消/已退款直接回 success）+ 验签 + 4 项数据校验（金额、seller_id、app_id、trade_status）。
6. **超时关单靠 Redisson `RDelayedQueue`**（10 分钟），无 ACK/重试/DLQ，Redis 丢数据或消费抛异常即"库存永久锁定"，只能靠每日 23:00 重置任务兜底。
7. **"对账"实际只有单笔主动查询**（`/pay/trade/check`）+ 前端轮询（`/order/pay/check`），**没有批量对账、没有定时补偿**。
8. **重写必须解决**：① 库存单一权威 + 幂等下单键；② 下单/支付/退款的状态机收口；③ 分片键与查询模式不匹配（首页按分类查但按 id 分片）；④ 四版本 + 双份扣减规则统一成一份；⑤ 明文密钥/口令。

---

## 1. 服务与基础设施配置

### 1.1 三服务基本信息

| 项 | program-service | order-service | pay-service |
|---|---|---|---|
| 端口 | **6086** | **8081** | **6087** |
| `spring.application.name` | `${prefix.distinction.name:ticket}-program-service` | `...-order-service` | `...-pay-service` |
| context-path | 未配置（默认 `/`） | 未配置（默认 `/`） | 未配置（默认 `/`） |
| 启动类 | `com.ticket.ProgramApplication`（`@EnableFeignClients @EnableScheduling @EnableTransactionManagement @EnableDiscoveryClient`） | `com.ticket.OrderApplication`（`@EnableFeignClients @EnableDiscoveryClient`；**缺 `@EnableScheduling`** ⇒ `OrderDataTask` 不生效；`@Transactional` 依赖 Boot 自动配置） | `com.ticket.PayApplication`（`@EnableTransactionManagement`） |
| 数据源驱动 | `org.apache.shardingsphere.driver.ShardingSphereDriver` | 同 | 同 |
| 数据源 URL | `jdbc:shardingsphere:classpath:shardingsphere-program-${profile}.yaml` | `...order-${profile}.yaml` | `...pay-${profile}.yaml` |
| 默认 profile | `local` | `local` | `local` |
| Redis | db0 / 127.0.0.1:6379 / timeout 3000 / jedis pool max-active 300 | db0 / 同 | db0 / 同 |
| Nacos | discovery 127.0.0.1:8848，nacos/nacos，`eager: true` | discovery 同（无 eager） | discovery 同 |
| Kafka | producer，`spring.kafka.topic=create_order` | consumer，group `create_order_data`，topic `create_order`，auto-commit=200ms，`auto-offset-reset=latest` | 无 |
| 其他 | ES `elasticsearch.ip/userName/passWord`；Redis Stream `streamName=invalid_program`、`consumerType=broadcast`；`delay.queue.corePoolSize=1/max=1/isolationRegionCount=4`；`bloom-filter.*`；`token.expire.time=40`(分) | `delay.queue.corePoolSize=12/max=24/isolationRegionCount=4`；`orderPayNotifyUrl`、`orderPayReturnUrl` 见 `application-local.yml`/`application-pro.yml` | `alipay.*`（appId/sellerId/gatewayUrl/商户私钥/支付宝公钥/contentKey，**明文**） |
| log4j2 | Console + RollingFile(100MB/天, 保留 30) + error 文件；pattern 含 `%X{traceId}`、`%X{skyWalkingTraceId}`；JSON Layout 仅在注释的 Logstash appender 中启用 | 结构相同 | 结构相同 |

证据：`ticket-services/ticket-program-service/src/main/resources/application.yml`、`ticket-services/ticket-order-service/src/main/resources/application.yml`、`ticket-services/ticket-pay-service/src/main/resources/application.yml`、三份 `log4j2.xml`、`ticket-services/ticket-program-service/src/main/java/com/ticket/ProgramApplication.java` 等。

### 1.2 对外路径的真实形态（重要）

三个服务都**没有设置** `server.servlet.context-path`，Controller 自带业务前缀；网关再加一层服务名路由并 `StripPrefix=2`：

```
网关: Path=/ticket/order/**  StripPrefix=2
最终外部 URL: https://host/ticket/order/order/alipay/notify
                         └─ 网关段 ┘└ Controller @RequestMapping("/order") ┘
```

因此：
- program：`/ticket/program/program/detail`、`/ticket/program/program/order/create/v4`、`/ticket/program/ticket/category/select/list/by/program` …
- order：`/ticket/order/order/pay`、`/ticket/order/order/alipay/notify` …
- pay：`/ticket/pay/pay/common/pay`、`/ticket/pay/pay/notify` …

证据：`ticket-services/ticket-gateway-service/src/main/resources/application-pro.yml:36-61`（路由与 StripPrefix）、`application-local.yml` 中 `orderPayNotifyUrl: .../ticket/order/order/alipay/notify`。

### 1.3 ShardingSphere 分片规则

通用：`props.sql-show: true`，`dataSources` 为 `ds_0/ds_1` 两个 HikariCP(MySQL)。

**program（`shardingsphere-program-local.yaml` / `-pro.yaml`，两份规则完全一致，仅连接串不同）**

| 逻辑表 | actualDataNodes | 分片键 | 库算法 | 表算法 |
|---|---|---|---|---|
| `d_program` | `ds_${0..1}.d_program_${0..1}` | `id` | `ds_${id % 2}` | `d_program_${id.intdiv(2) % 2}` |
| `d_program_group` | 同上 | `id` | `ds_${id % 2}` | `d_program_group_${id.intdiv(2) % 2}` |
| `d_program_show_time` | 同上 | `program_id` | `ds_${program_id % 2}` | `d_program_show_time_${program_id.intdiv(2) % 2}` |
| `d_seat` | 同上 | `program_id` | `ds_${program_id % 2}` | `d_seat_${program_id.intdiv(2) % 2}` |
| `d_ticket_category` | 同上 | `program_id` | `ds_${program_id % 2}` | `d_ticket_category_${program_id.intdiv(2) % 2}` |
| `d_program_category` | **broadcastTables** | — | 广播到所有库 | — |

**order（`shardingsphere-order-local.yaml` / `-pro.yaml`）**

| 逻辑表 | actualDataNodes | 分片键 | 算法类 |
|---|---|---|---|
| `d_order` | `ds_${0..1}.d_order_${0..3}` | complex：`order_number, user_id` | 库 `com.ticket.shardingsphere.DatabaseOrderComplexGeneArithmetic`（`sharding-count=2`，`table-sharding-count=4`）；表 `TableOrderComplexGeneArithmetic`（`sharding-count=4`） |
| `d_order_ticket_user` | `ds_${0..1}.d_order_ticket_user_${0..3}` | 同 | 同上 |
| bindingTables | `d_order,d_order_ticket_user` | — | 绑定表，同分片键 JOIN 不跨库 |

算法真实行为（`ticket-spring-cloud-framework/ticket-service-common/src/main/java/com/ticket/shardingsphere/*.java`）：
- 取值优先级：`order_number` > `user_id`；都没有则返回全部节点（全路由）。
- 表：`(shardingCount - 1) & value` = `order_number & 3`。
- 库（基因法）：对 value 的二进制串取**低 `log2(4)=2` 位**得到 `gene`（形如 `"01"`），再 `gene.hashCode() ^ (hashCode>>>16)`，然后 `& (数据库数-1)`。
  - 因为 `"00".hashCode()=1536`、`"01"=1537`、`"10"=1567`、`"11"=1568`，`&1` 后得到映射：**uid%4=0→ds_0、1→ds_1、2→ds_1、3→ds_0**（我按 Java `String.hashCode` 复算验证）。
- 订单号由 `SnowflakeIdGenerator.getOrderNumber(userId, 4)` 生成：`((ts-1288834974657)<<22) | datacenter<<17 | worker<<12 | sequence<<2 | (userId % 4)`，即**低 2 位就是表号**，与表算法 `&3` 完全自洽。
- 扩容风险：低 2 位硬编码 4 表，无法像标准基因法那样在扩容后保持路由（注释里"pro 版本已优化"即指此）。

**pay（`shardingsphere-pay-local.yaml` / `-pro.yaml`）**

| 逻辑表 | actualDataNodes | 分片键 | 库算法 | 表算法 |
|---|---|---|---|---|
| `d_pay_bill` | `ds_${0..1}.d_pay_bill_${0..1}` | `out_order_no`（**字符串**） | `ds_${Math.abs(out_order_no.hashCode()) % 2}` | `d_pay_bill_${(Math.abs(hashCode).intdiv(2)) % 2}` |
| `d_refund_bill` | `ds_${0..1}.d_refund_bill_${0..1}` | `out_order_no` | `ds_${Math.abs(hashCode) % 2}` | `d_refund_bill_${(abs.intdiv(2)) % 2}` |

注意：pay 用**字符串**订单号哈希，order 用**long 订单号**位运算，两套分片语义完全不同；order 号在 pay 侧丢失了"低 2 位 = 表号"的结构（用普通 `String.hashCode`），跨服务无法互相推导分片。

### 1.4 Redis key 前缀

`RedisKeyBuild.createRedisKey` 会在枚举 key 前拼 `${prefix.distinction.name}-`，默认得到 `ticket-` 前缀（`ticket-redis-tool-framework/ticket-redis-framework/src/main/java/com/ticket/redis/RedisKeyBuild.java:31-38`、`ticket-common/.../core/SpringUtil.java`）。

### 1.5 log4j2 与可观测性配置（三个服务同构）

| 项 | 内容 |
|---|---|
| 配置文件 | `src/main/resources/log4j2.xml`（program/order/pay 三份，仅 `PROJECT_NAME` 不同：`program-service`/`order-service`/`pay-service`，`ENV=local`、`FILE_NAME=log` 写死） |
| Appender | ① `Console`（SYSTEM_OUT，ThresholdFilter INFO）；② `RollingFile` → `./logs/{svc}/log.log`，按天(`TimeBasedTriggeringPolicy interval=1 modulate=true`)+100MB 滚动，gzip，`max=30`；③ `RollingFileError` → `log-error.log`（只有 ERROR），同滚动策略 |
| Pattern | `[{svc}] [%X{traceId}] [%X{skyWalkingTraceId}] %d{yyyy-MM-dd HH:mm:ss} %5p %c{1}:%L - %m%n`，UTF-8 |
| 遥测字段来源 | `BaseParameterFilter` 把请求头 `traceId`、`gray`、`userId`、`code` 同时放进 `BaseParameterHolder`(ThreadLocal) 与 MDC，因此日志可串链路；线程池通过 `BaseThreadPool.wrapTask` 透传上下文 |
| JSON 日志 | `ticket-common/src/main/java/com/ticket/log4j/TicketJsonLayout.java`（含 `BaseJsonLayout`、`JsonWriterBuilder`）能力已实现，但三份 log4j2 里对应的 `Socket`→Logstash appender **被注释**，默认输出纯文本 |
| 日志内容风险 | `BaseParameterFilter` 打印完整 requestBody（含购票人实名信息）；`PayService.notify`/`OrderService.alipayNotify` 打印回调全参数 —— 无脱敏 |
| 监控/文档 | `management.endpoints.web.exposure.include=*`、`management.prometheus.metrics.export.enabled=true`、`management.metrics.tags.application=program-service/order-service/pay-service`；`springdoc` + `knife4j`（`/v3/api-docs`、`/swagger-ui.html`、knife4j 增强开启且 `production: false`） |
| MyBatis | `mybatis-plus.configuration.log-impl=StdOutImpl`（**全量 SQL 打到 stdout**）、`local-cache-scope=statement`、逻辑删除字段 `status`（1 正常 / 0 删除） |
| 加密 | `jasypt.encryptor.password=已脱敏`、算法 `PBEWithMD5AndDES`，直接写在每个 application.yml（密钥本身明文） |

---

## 2. 数据表

### 2.1 逻辑表 → 物理表

| 服务 | 逻辑表 | 物理表 | 说明 |
|---|---|---|---|
| program | `d_program` | `d_program_{0,1}` × `ticket_program_{0,1}` | 节目主体 |
| program | `d_program_group` | `d_program_group_{0,1}` × 2 库 | 节目分组（同系列多场） |
| program | `d_program_show_time` | `d_program_show_time_{0,1}` × 2 库 | 演出时间（1 节目 1 条，见 2.3） |
| program | `d_ticket_category` | `d_ticket_category_{0,1}` × 2 库 | 票档/价格/总量/余量 |
| program | `d_seat` | `d_seat_{0,1}` × 2 库 | 座位（可选项座节目） |
| program | `d_program_category` | 每库一份 `d_program_category` | 广播表，一/二级分类 |
| order | `d_order` | `d_order_{0..3}` × 2 库 | 订单主表 |
| order | `d_order_ticket_user` | `d_order_ticket_user_{0..3}` × 2 库 | 购票人×座位 明细行 |
| pay | `d_pay_bill` | `d_pay_bill_{0,1}` × 2 库 | 支付单 |
| pay | `d_refund_bill` | `d_refund_bill_{0,1}` × 2 库 | 退款单 |

### 2.2 节目域表结构（来自 `sql/cloud/ticket_program_0.sql` DDL，`ticket_program_1.sql` 同构）

**`d_program`（节目表）** — 主键 `id bigint`（雪花），`program_group_id`、`prime`、`area_id`、`program_category_id`、`parent_program_category_id`、`title varchar(512)`、`actor varchar(256)`、`place varchar(100)`、`item_picture text`、`pre_sell tinyint`、`pre_sell_instruction`、`important_notice`、`detail text NOT NULL`、`per_order_limit_purchase_count int default 6`、`per_account_limit_purchase_count int default 6`、以及 20+ 条"须知"文本字段（`refund_ticket_rule`、`delivery_instruction`、`entry_rule`、`child_purchase`、`invoice_specification`、`real_ticket_purchase_rule`、`abnormal_order_description`、`kind_reminder`、`performance_duration`、`entry_time`、`min_performance_count`、`main_actor`、`min_performance_duration`、`prohibited_item`、`deposit_specification`）、`total_count`、`permit_refund tinyint`、`refund_explain`、`rel_name_ticket_entrance`、`rel_name_ticket_entrance_explain`、`permit_choose_seat tinyint`、`choose_seat_explain`、`electronic_delivery_ticket`、`electronic_delivery_ticket_explain`、`electronic_invoice`、`electronic_invoice_explain`、`high_heat`、`program_status tinyint default 1`、`issue_time datetime`、公共列 `create_time`、`edit_time`、`status tinyint default 1`。
索引：`PRIMARY(id)`、`KEY program_group_id_idx(program_group_id)`、`KEY issue_time_idx(issue_time)`。**没有 area/category 索引**（而列表查询恰恰按这两个维度过滤 → 见 §12）。

**`d_program_show_time`（演出时间）**：`id`、`program_id`、`show_time datetime`、`show_day_time datetime`（截断到天，用于日历/范围查询）、`show_week_time varchar(64)`、`area_id`、公共列。索引 `PRIMARY(id)`、`program_id_idx`、`show_time_idx`、`show_day_time_idx`。**表里没有 `program_id` 唯一约束**，但业务上 `selectOne(program_id=?)` 视作 1:1（`ProgramShowTimeService.selectProgramShowTimeByProgramId`）。

**`d_ticket_category`（票档）**：`id`、`program_id`、`introduce varchar(256)`、`price decimal(10,0)`、`total_number bigint`、`remain_number bigint`、公共列。仅 `PRIMARY(id)` —— **余票扣减目标表没有 program_id 索引**，而 `batchUpdateRemainNumber` 的 where 同时用 `id + program_id`（`ticket-services/ticket-program-service/src/main/resources/mapper/TicketCategoryMapper.xml:39-47`）。

**`d_seat`（座位）**：`id bigint AUTO_INCREMENT`（注意：与其它表的雪花 id 不同，`Seat` 实体用 `@TableId(type = IdType.AUTO)`，`SeatService.batchAdd` 不设 id）、`program_id`、`ticket_category_id`、`row_code int`、`col_code int`、`seat_type int`、`price decimal(10,0)`、`sell_status int default 1`（1 未售 / 2 锁定 / 3 已售）、公共列。索引 `PRIMARY(id)`、`program_id_idx`、`row_code_idx`、`col_code_idx`；**没有 `(program_id, ticket_category_id)` 复合索引**。

**`d_program_group`（节目分组）**：`id`、`program_json text`（冗余节目简要信息 JSON 数组）、`recent_show_time`、公共列，仅主键。

**`d_program_category`（分类，广播表）**：`id bigint AUTO_INCREMENT`、`parent_id`（0 为一级）、`name`、`type int`（1 一级 / 2 二级）、公共列；唯一键 `(parent_id,name,type)`，另有 `parent_id`、`ctype(type)` 索引。

### 2.3 节目 ↔ 票档 ↔ 座位 关系

```
d_program (id) 1 ──── 1 d_program_show_time (program_id)
    │  program_group_id  N ──── 1 d_program_group (id)
    │  parent_program_category_id N ──── 1 d_program_category(parent_id=0)
    │  program_category_id        N ──── 1 d_program_category(parent_id≠0)
    ├── 1 ──── N d_ticket_category (program_id)           ← 票档：价格/总量/余量
    └── 1 ──── N d_seat (program_id, ticket_category_id)  ← 座位：物理座，隶属某票档
```

- 不选座的节目只有 `d_ticket_category.remain_number`，没有 `d_seat` 行；选座节目两者都有，且 Redis 里座位状态独立于余票计数（两份数据需同时扣）。
- `d_seat.price` 与 `d_ticket_category.price` 冗余；下单计价以 `d_seat.price` 为准（`buildCreateOrderParam` 对 `SeatVo.price` 求和）。
- `d_order_ticket_user.seat_id` 指向 `d_seat.id`，但**没有外键**；订单里同时冗余 `seat_info` 文本（"N排M列"）。

### 2.4 订单域表结构（`sql/cloud/ticket_order_0.sql` / `_1.sql`）

**`d_order`**：`id bigint`（雪花）、`order_number bigint`（雪花基因法）、`program_id`、`program_item_picture varchar(1024)`、`user_id`、`program_title varchar(512)`、`program_place varchar(100)`、`program_show_time datetime`、`program_permit_choose_seat tinyint`、`distribution_mode varchar(256)`、`take_ticket_mode varchar(256)`、`order_price decimal(10,0)`、`pay_order_type int`、`order_status int default 1`（1 未支付/2 已取消/3 已支付/4 已退单）、`create_order_time`、`cancel_order_time`、`pay_order_time`、公共列。
索引：`PRIMARY(id)`、**`UNIQUE d_order_order_number_IDX(order_number)`**、`user_id_IDX(user_id)`、`program_id_IDX(program_id)`。
注意：订单表**大量冗余节目快照**（标题/图片/地点/演出时间），是为了查订单不再回查节目服务；代价是节目改期后订单快照不更新。

**`d_order_ticket_user`**：`id bigint`、`order_number`、`program_id`、`user_id`、`ticket_user_id`（购票人）、`seat_id`、`seat_info varchar(100)`、`ticket_category_id`、`order_price`、`pay_order_price`、`pay_order_type`、`order_status int default 1`、`create_order_time`、`cancel_order_time`、`pay_order_time`、公共列。
索引：`PRIMARY(id)`、`order_id_IDX(order_number)`、`user_id_IDX`、`ticket_user_id_IDX`、`create_order_time_IDX`。

### 2.5 支付域表结构（`sql/cloud/ticket_pay_0.sql` / `_1.sql`）

**`d_pay_bill`（支付单）**：`id bigint`（雪花）、`pay_number varchar(64)`（支付流水号，**代码从未写入**）、`out_order_no varchar(64) NOT NULL`（商户订单号 = 订单号字符串）、`pay_channel varchar(64)`、`pay_scene varchar(64)`（代码写死 `"生产"`）、`subject varchar(512)`、`trade_number varchar(256)`（三方交易号，**代码从未写入**）、`pay_amount decimal(10,0) NOT NULL`、`pay_bill_type int NOT NULL`、`pay_bill_status int default 1`（1 未支付/2 已取消/3 已支付/4 已退单）、`pay_time`、公共列。
索引：`PRIMARY(id)`、**`UNIQUE d_pay_bill_out_order_no_IDX(out_order_no)`**。

**`d_refund_bill`（退款单）**：`id bigint`、`out_order_no varchar(64) NOT NULL`、`pay_bill_id bigint`、`refund_amount decimal(10,0)`、`refund_status int default 1`（1 未退款/2 已退款）、`refund_time`、`reason varchar(50)`、公共列。
索引：`PRIMARY(id)`、**`UNIQUE d_refund_bill_out_order_no_IDX(out_order_no)`** ⇒ **一个订单只能退一次，不支持部分多次退款**（与 `RefundDto.amount` 允许小于支付额矛盾，二次退款会被唯一键挡掉）。

另：`ticket_program_0/1.sql` 末尾有 Seata AT 的 `undo_log` 表 DDL，但**全仓库 pom 与 Java 代码均无 Seata 依赖/`@GlobalTransactional`**（已检索 `pom.xml` 与 `*.java`），`undo_log` 属于建表脚本残留或模板遗留，当前链路**没有分布式事务**。

### 2.6 完整 DDL + 种子数据

见同目录：`sql/program.sql`、`sql/order.sql`、`sql/pay.sql`（含注释、索引、每逻辑表 3~10 行种子，按分片算法放置）。

---

## 3. 核心业务流程时序

### 3.1 主链路（列表 → 详情 → 选票档 → 下单 → 支付 → 回调 → 状态流转 → 超时取消 → 退票）

```mermaid
sequenceDiagram
  autonumber
  participant U as 前端
  participant G as 网关 6085
  participant P as program 6086
  participant R as Redis
  participant ES as Elasticsearch
  participant O as order 8081
  participant K as Kafka
  participant PAY as pay 6087
  participant A as 支付宝网关
  participant DB as MySQL(ShardingSphere)

  U->>G: POST /ticket/program/program/home/list | /page | /search
  G->>P: /program/home/list (StripPrefix=2)
  P->>ES: 按 areaId/parentCategoryId/prime 查询 program 索引(先 ES)
  alt ES 空/异常
    P->>DB: d_program left join d_program_show_time(全路由到 4 张表, union/limit)
  end
  P-->>U: ProgramHomeVo / PageVo<ProgramListVo>

  U->>G: POST /ticket/program/program/detail/v2
  G->>P: /program/detail/v2
  P->>P: 布隆过滤器校验 id 是否存在(防穿透)
  P->>P: Caffeine 本地缓存 → 未命中查 Redis → 未命中加读锁回源 DB
  P->>P: 异步预热购票人列表/账户订单数(BusinessThreadPool)
  P->>R: 票档列表哈希 + 余票哈希(懒加载回填, TTL=距开演秒数)
  P-->>U: ProgramVo(+ticketCategoryVoList+showTime)

  U->>G: POST /ticket/program/seat/relate/info (选座节目)
  G->>P: /seat/relate/info
  P->>R: Lua programSeat.lua: HVALS 未售+锁定+已售 三个 hash
  P-->>U: SeatRelateInfoVo(按价格分组的座位图)

  U->>G: POST /ticket/program/program/order/create/v4
  G->>P: /program/order/create/v4
  P->>P: @RepeatExecuteLimit(userId+programId) 互斥 + 本地 ReentrantLock(programId+ticketCategoryId 排序加锁)
  P->>P: 复合校验: 节目存在/限购/购票人不重复/座位参数齐全/实名
  P->>R: Lua programDataCreateOrderResolution.lua 原子校验+扣余票+移座位+返回座位
  P->>O: Kafka topic ticket-create_order 发送 OrderCreateDto(消息内含 createOrderTime)
  P->>R: 发 Redisson 延迟消息 10min(d_delay_order_cancel_topic)
  P-->>U: orderNumber

  K->>O: CreateOrderConsumer 消费
  O->>O: 若 now-createOrderTime>5000ms 判定废单 → 回滚 Redis 库存(CANCEL) 并丢弃
  O->>DB: insert d_order(status=1) + d_order_ticket_user(batch)
  O->>R: INCRBY account_order_count(userId,programId) +N
  Note over O,R: createMq 结果写 order_mq 缓存 1 分钟

  U->>G: POST /ticket/order/order/pay
  G->>O: /order/pay
  O->>DB: 查订单, 校验状态(未支付)/价格必须等于 orderPrice
  O->>PAY: Feign /pay/common/pay(PayDto 含 notifyUrl/returnUrl)
  PAY->>DB: 查 pay_bill(唯一 out_order_no), 非未支付则拒
  PAY->>A: AlipayTradePagePay(pageExecute POST)
  PAY-->>O: 支付宝表单 HTML
  O-->>U: HTML → 浏览器跳支付宝

  A->>G: 异步 POST /ticket/order/order/alipay/notify (form)
  G->>O: /order/alipay/notify
  O->>O: Redisson 锁 update_order_status_lock:{orderNumber}
  O->>DB: 查订单
  alt 订单已取消(用户/超时)
    O->>PAY: Feign /pay/refund(全额)
    O->>DB: update order_status=4(已退单)
    O-->>A: success
  else 订单未支付
    O->>PAY: Feign /pay/notify(params)
    PAY->>PAY: rsaCheckV1 验签 + 金额/seller_id/app_id/trade_status 校验
    PAY->>DB: pay_bill_status 1→3
    PAY-->>O: NotifyVo{payResult=success,outTradeNo}
    O->>DB: updateOrderRelatedData(PAY): 订单/明细 status=3 + pay_order_time
    O->>R: Lua OrderProgramDataResolution(status=3): 座位 锁定hash→已售hash
    O->>O: 发延迟消息 1s(d_delay_operate_program_data_topic)
    O-->>A: success
  end

  P->>R: 消费 d_delay_operate_program_data_topic(1s 后)
  P->>DB: update d_seat.sell_status=3 + d_ticket_category.remain_number-N (事务, 已售校验)

  U->>G: POST /ticket/order/order/pay/check (前端轮询)
  G->>O: /order/pay/check
  O->>PAY: /pay/trade/check (主动查支付宝 AlipayTradeQuery)
  PAY->>PAY: 渠道状态 → PayBillStatus, 金额一致性校验, 回写 pay_bill
  O->>O: 与订单状态不一致则 updateOrderRelatedData(PAY|CANCEL)
  O-->>U: OrderPayCheckVo

  Note over P,O: 10 分钟后
  R-->>O: Redisson RDelayedQueue 到期投递 d_delay_order_cancel_topic
  O->>O: DelayOrderCancelConsumer → initiateCancel(仅未支付可取消)
  O->>DB: 订单/明细 status=2, cancel_order_time
  O->>R: Lua OrderProgramDataResolution(status=2): 锁定hash→未售hash 且 余票 +N
  O->>R: DECRBY account_order_count
```

文字版关键点（便于不看图）：
1. **列表**优先走 ES，ES 返回空才回退 DB（`selectHomeList`/`selectPage`）；DB 回退时会跨 4 张物理表。
2. **详情**是典型多级缓存：Caffeine(本地) → Redis → DB，读锁 + 双重检查防击穿；布隆过滤器防穿透；登录用户还会异步预热"购票人列表""该节目历史订单数"。
3. **票档/余票/座位**三份 Redis 结构全部懒加载（读时从 DB 回填），TTL = 距开演剩余秒数。
4. **下单**：V4 路径 = 本地锁 → 复合校验 → Lua 原子扣减 → Kafka 发消息 → 立即发 10 分钟延迟关单消息 → 返回订单号（订单此时可能尚未落库！）。用户拿到号立刻支付时，若 Kafka 消费慢于支付回调，`/order/pay` 会 `ORDER_NOT_EXIST` —— 前端需要靠 `order_mq` 缓存/轮询兜底，这是真实缺陷。
5. **支付成功**：Redis 座位立刻置"已售"，DB 由 1 秒延迟队列追平（若该消息丢失，DB 永久停留在"锁定"，只能等每日重置）。
6. **超时关单**：延迟队列到期 → `initiateCancel`（"只有未支付可取消"）→ DB 回滚 + Redis 座位回未售 + 余票 +N + 账户订单数 -N。
7. **退票**：正常链路**没有用户退票接口**；只有"订单已取消但钱到了"的异常补偿路径（`alipayNotify` / `payCheck` 内调 `payClient.refund`）。`PayController /pay/refund` 存在但没有业务入口调用方（除上述补偿）。这是重写必须补齐的功能缺口。

### 3.2 缓存预热 / 多级缓存 / ES 数据装载

| 时机 | 动作 | 证据 |
|---|---|---|
| 启动后 `ApplicationPostConstruct` 顺序 2 | `ProgramShowTimeRenewal`：把 2 天内开演的 show_time 顺延 1 个月、更新 `d_program_group.recent_show_time`、删 ES index、清 Redis+本地缓存 | `service/init/ProgramShowTimeRenewal.java` |
| 顺序 3 | `ProgramElasticsearchInitData`：**先删索引再重建**，遍历所有上架节目写入 `ticket-program` 索引（mapping 硬编码 20 字段） | `service/init/ProgramElasticsearchInitData.java:93-135` |
| 顺序 4 | `ProgramBloomFilterInit`：把所有上架节目 id 写入 Redisson `RBloomFilter`（`ticket-program-detail-bloom-filter`，1000 期望/0.01 误判） | `service/init/ProgramBloomFilterInit.java` |
| 每日 23:00 | `ProgramDataTask`：逐节目 `resetExecute`（座位全部回未售、余票回总量、删 Redis+本地缓存）→ 顺延演出时间 → 重建 ES | `service/scheduletask/ProgramDataTask.java:39-59` |
| 每日 23:00 | `OrderDataTask`：`delete from d_order where order_status in (1,2,3,4)` 与 `d_order_ticket_user` 全删（演示用"每日清零"）。**注意：order 服务启动类没有 `@EnableScheduling`，该任务实际不会执行**（死代码；若真被启用则为数据灾难） | `scheduletask/OrderDataTask.java`、`mapper/OrderMapper.xml:30-34`、`OrderApplication.java` |
| 运行期 | Redis Stream `invalid_program`（broadcast）广播节目下架 → 各实例删本地缓存 | `service/redisstreamconsumer/ProgramRedisStreamConsumer.java`、`application.yml:39-41` |

---

## 4. 订单创建 4 个版本

入口（`controller/ProgramOrderController.java`）：`POST /program/order/create/v1|v2|v3|v4`，按 `ProgramOrderVersion` 从 `ProgramOrderContext` 取策略。

| 版本 | 分布式锁 | 库存扣减 | 订单落库 | 失败补偿 | 结论 |
|---|---|---|---|---|---|
| **V1** | `@RepeatExecuteLimit(name=create_program_order, keys=userId+programId)` + `@ServiceLock(name=d_program_order_create_v1_lock, keys=programId)`（Reentrant，waitTime 默认 10s） | `ProgramOrderService.create`：从 Redis `seatResolution`+`remainNumber` **读出**→ Java 校验→ `programDataResolution.lua` **写入**（读后写，非原子） | Feign `OrderClient.create` **同步** | Feign 返回非成功 → `updateProgramCacheDataResolution(CANCEL)` 回滚 Redis；DB 侧不保证 | 锁粒度=整个节目，吞吐最差；存在超卖窗口 |
| **V2** | `@RepeatExecuteLimit` + 手写多锁：按 `programId+ticketCategoryId` 排序后依次加 **本地 ReentrantLock** 与 **Redisson RLock** | 同 V1（同一个 `create` 方法） | 同 V1 同步 Feign | 同 V1 | 锁粒度细化到票档，但"读后写"问题未解 |
| **V3** | `@RepeatExecuteLimit` + `BaseProgramOrder.localLockCreateOrder`：按票档排序加多把本地锁 | `createNew` → `programDataCreateOrderResolution.lua` **原子**校验+扣减（余票、座位状态、价格） | Feign 同步 | Feign 失败 → 仍走 `updateProgramCacheDataResolution(CANCEL)` 补偿 | 库存正确性达标；同步 RPC 拖长事务外时间 |
| **V4（最终采用）** | 同 V3（本地锁） | 同 V3（同一段 `createNew` 前半段） | **Kafka 异步**：`createOrderByMq` 发送 `ticket-create_order`，用 `CountDownLatch` 只等"发送成功"，不等"落库" | 发送失败 → 回滚 Redis；消费端发现消息延迟 >5s → 判废单并回滚 Redis | 当前主用版本（`/create/v4`）；仍非端到端可靠 |

证据：`service/strategy/impl/ProgramOrderV1..V4Strategy.java`、`service/strategy/BaseProgramOrder.java`、`service/ProgramOrderService.java`、`service/kafka/CreateOrderSend.java`、`service/kafka/CreateOrderConsumer.java`（`MESSAGE_DELAY_TIME=5000`）。

**"最终采用 V4" 的硬证据**：前端 `vue3/.env.development` 与 `vue3/.env.production` 均配置 `VITE_CREATE_ORDER_VERSION = 4`（注释："值选择为 1 到 4，4 为异步方式"），`vue3/src/views/order/index.vue:309-394` 按该变量分支；仅 V4 分支在成功后 `startPolling(orderNumber, now)` + 10 秒超时，轮询 `/order/get/cache` 确认订单是否已异步落库 —— 与 V4 的 Kafka 异步落单完全对应。V1/V2/V3 分支只做一次性 `router.replace('/order/payMethod')`。

### 4.1 伪代码：V1/V2 扣减（读后写，勿复用）

```text
create(dto):
  showTime   = cache.showTime(dto.programId)                  # 本地→Redis→DB
  categories = 按 dto 的票档 id 取 TicketCategoryVo（含价格）
  remainMap  = {}; seatVos = []
  for c in categories:
      seatVos  += 座位服务.selectSeatResolution(programId, c.id, ttl=距开演秒)  # 懒加载 3 个 hash
      remainMap += 余票服务.getRedisRemainNumberResolution(programId, c.id)     # 懒加载 remain hash
  if dto.seatDtoList 非空:
      按票档统计购买数 → 任一 > remain → 抛"余票不足"
      用 (rowCode-colCode) 在"未售"座位里定位 → 未找到抛"座位未售"
      parameterPrice = Σ dto.price ; databasePrice = Σ seat.price
      if parameterPrice > databasePrice: 抛"价格错误"       # 注意：不是 !=
  else:
      若 ticketCount > remain → 抛"余票不足"
      purchaseSeats = SeatMatch.findAdjacentSeatVos(该票档未售座位, ticketCount)  # 同行连续→同列连续→随机
      不够 → 抛"座位已占用"
  # 此刻到写 Redis 之间没有锁保护，两个线程可同时通过校验 ⇒ 超卖
  updateProgramCacheDataResolution(programId, purchaseSeats, NO_PAY):
      Lua programDataResolution.lua(HINCRBY remain -N; HDEL 未售 hash; HMSET 锁定 hash)
  return doCreate(dto, purchaseSeats)
```

### 4.2 伪代码：V3/V4 原子扣减（`createOrderOperateProgramCacheResolution`）

```text
createOrderOperateProgramCacheResolution(dto):
  # 前置"预热"：先把该节目所有票档的座位 3 hash 与余票 hash 从 DB 回填到 Redis
  for c in 该节目所有票档: seatService.selectSeatResolution(...); ticketCategoryService.getRedisRemainNumberResolution(...)
  type = dto.seatDtoList 非空 ? "1" : "2"
  ARGV[1] = JSON[{ticketCategoryId, ticketCount, remainHashKey}]     # 逐票档
  ARGV[2] = JSON[{seatNoSoldHashKey, seatDataList:[SeatDto...]}]      # 仅 type=1
  KEYS = [type, 未售hash模板, 锁定hash模板, programId]                 # 注意：KEYS[2]/[3] 是模板不是 key
  res = Lua programDataCreateOrderResolution.lua(KEYS, ARGV)
  if res.code != 0: 抛对应 BaseCode（40001/40002/40003/40004/40008/40010/40011）
  return res.purchaseSeatList                                        # 服务端定价的座位快照
```

### 4.3 伪代码：V4 订单落库（Kafka 生产 + 消费）

```text
doCreateV2(dto, seats):
  orderCreateDto = buildCreateOrderParam(dto, seats)
  orderNumber    = kafka 发送并等待"发送成功"（latch.await，无超时！）
  发送失败 → updateProgramCacheDataResolution(programId, seats, CANCEL) 并抛异常
  delayQueue.send("d_delay_order_cancel_topic", {orderNumber}, 10, MINUTES)
  return orderNumber

# order 服务消费
onMessage(record):
  dto = JSON.parse
  if now - dto.createOrderTime > 5000:
       按 ticketCategory 聚合 seatId → updateProgramRelatedDataMq(CANCEL)   # 回滚库存
       return                                                           # 丢弃
  createMq(dto):
       @RepeatExecuteLimit(orderNumber) + @Transactional
       create(dto): 若 order_number 已存在 → 抛 ORDER_EXIST（唯一索引兜底）
                    insert d_order + saveBatch d_order_ticket_user
                    INCRBY account_order_count(userId,programId) +N
       set order_mq:{orderNumber} = orderNumber, TTL 1min
```

### 4.4 伪代码：订单参数组装（服务端定价）

```text
buildCreateOrderParam(dto, purchaseSeats):
  programVo = 节目简要信息(本地缓存→Redis)             # 标题/图片/地点/演出时间/是否选座
  orderNumber = snowflake.getOrderNumber(dto.userId, 4)   # 低 2 位 = 分表号
  orderPrice  = Σ purchaseSeats.price                     # 以 DB 座位价为准，忽略入参价
  for i, ticketUserId in dto.ticketUserIdList:
      seat = purchaseSeats[i] (缺失抛"座位不存在")
      明细 = {orderNumber, programId, userId, ticketUserId,
              seatId=seat.id, seatInfo="R排C列", ticketCategoryId=seat.ticketCategoryId,
              orderPrice=seat.price, createOrderTime=now}
```

⚠️ `dto.ticketUserIdList.size()` 与 `purchaseSeats.size()` 只是靠"复合校验里 seatDtoList.size == ticketUserIdList.size"间接相等；自动配座（type=2）时若 Lua 返回座位少于购票人，`purchaseSeats[i]` 会越界抛 `SEAT_NOT_EXIST`。

---

## 5. Redis 库存设计（重点）

### 5.1 key 结构（实际字符串，`ticket-` = `prefix.distinction.name` 默认值）

| 用途 | Key 模板 | 结构 | 值 | TTL |
|---|---|---|---|---|
| 节目详情 | `ticket-d_program_{programId}` | String(JSON) | `ProgramVo` | 距开演秒数 |
| 节目分组 | `ticket-d_program_group_{groupId}` | String(JSON) | `ProgramGroupVo` | 距 `recentShowTime` 秒数 |
| 演出时间 | `ticket-d_program_show_time_{programId}` | String(JSON) | `ProgramShowTime` | 距开演秒数 |
| 票档列表 | `ticket-d_program_ticket_category_list_{programId}` | String(JSON List) | `List<TicketCategoryVo>` | 距开演秒数 |
| 分类字典 | `ticket-d_program_category_hash` | Hash | id → `ProgramCategory` | 无（常驻） |
| **余票** | `ticket-d_program_ticket_remain_number_hash_resolution_{programId}_{ticketCategoryId}` | Hash | `ticketCategoryId`(字符串) → `remainNumber` | 距开演秒数 |
| **未售座位** | `ticket-d_program_seat_no_sold_resolution_hash_{programId}_{ticketCategoryId}` | Hash | `seatId` → `SeatVo` JSON | 距开演秒数 |
| **锁定座位** | `ticket-d_program_seat_lock_resolution_hash_{programId}_{ticketCategoryId}` | Hash | 同上 | 距开演秒数 |
| **已售座位** | `ticket-d_program_seat_sold_resolution_hash_{programId}_{ticketCategoryId}` | Hash | 同上 | 距开演秒数 |
| 购票人列表 | `ticket-d_ticket_user_list_{userId}` | String(JSON List) | `List<TicketUserVo>` | 无（登录态失效前） |
| 账户订单数 | `ticket-d_account_order_count_{userId}_{programId}` | String | 计数 | token 过期 +1 分钟 |
| MQ 落单结果 | `ticket-d_order_mq_{orderNumber}` | String | orderNumber | 1 分钟 |

`SeatVo` 里的 `sellStatus` 是"冗余在 value 内"的状态（1/2/3），与"在哪个 hash 里"双重表达，一旦迁移脚本漏改 value 就会不一致（Lua type=1 同时校验 hash 命中与 `sellStatus`）。

### 5.2 状态机（座位维度）

```
        create(V4)                pay(回调/轮询)             refund/异常补偿
未售hash ──────────► 锁定hash ──────────────► 已售hash ─────────────► 已售(不变)
   ▲   sellStatus=2      │ sellStatus=3
   │                     │
   └─────────────────────┘  cancel / 超时 / MQ 废单
        sellStatus=1        (锁定hash → 未售hash, remain +N)
```

余票计数 `remain` 只在两处变：**下单成功 -N**、**取消/超时 +N**；支付成功不再减（下单已减）。所以 `remain` 语义是"未锁定+已锁定未支付"的可售量，而 DB `remain_number` 语义是"未售出量"，两者**在支付后由 1s 延迟队列追平**，短暂不一致是设计内的。

### 5.3 Lua 脚本逐行注释

#### 5.3.1 `programDataCreateOrderResolution.lua`（V3/V4 唯一原子入口，137 行）

入参：`KEYS[1]=type("1" 指定座位 / "2" 自动配座)`，`KEYS[2]=未售 hash key 模板`，`KEYS[3]=锁定 hash key 模板`，`KEYS[4]=programId`；`ARGV[1]=ticketCountList JSON`，`ARGV[2]=seatDataList JSON`。

| 行 | 代码 | 作用/注意 |
|---|---|---|
| 1-4 | 取 type/两个模板/participant programId | **KEYS[2]/KEYS[3] 是含 `%s` 的模板而非真实 key**，Redis Cluster 下无法用 hash tag 保证同槽；单机/主从无碍 |
| 5-7 | `cjson.decode(ARGV[1])`，初始化 `purchase_seat_list`/两个价累计 | 价累计是"累计总额"而非"逐座" |
| 9-39 | `find_adjacent_seats(all_seats, seat_count)`：按 `rowCode`→`colCode` 排序，滑动窗口找"同行且列号连续 +1"的 `seat_count` 个座位 | 只找**同一排连续**；找不到返回空表（不做跨排/同列兜底，与 Java `SeatMatch` 不一致） |
| 41 | `if type == 1` | 指定座位分支 |
| 42-54 | 遍历票档：`HGET` 余票；**nil → 返回 40010 票档不存在**；`count > remain` → 40011 余票不足 | 校验阶段不改数据 |
| 55-80 | 遍历 `ARGV[2]` 中每个票档的 `seatDataList`：`HGET` 未售 hash（按 `seat_dto.id`）；**nil → 40001 座位不存在**；`sellStatus==2 → 40002 已锁定`；`==3 → 40003 已售卖`；加入 `purchase_seat_list`；累计 `total_seat_dto_price`（客户端价）与 `total_seat_vo_price`（Redis 价）；**`dto价 > vo价` → 40008 价格错误** | ① 逐座检查与累计检查用同一 if，属"累计比较"，客户端可在一座上抬价、另一座压价使总额相等而通过；② 只拦"高于"，低价不拦（最终由订单价=DB 价 + 支付金额强校验兜住）；③ `40001` 实际语义被复用为"座位不在未售集合" |
| 82-107 | `type == 2` 自动配座：先同票档余票校验；`HVALS` 未售 hash → 反序列化 → `find_adjacent_seats`；不足 → 40004 座位已占用 | 座位数按"票档"逐个匹配，**多票档时后一个票档的匹配结果会覆盖 `purchase_seat_list`**（代码用 `=` 赋值，不是累加）→ 多票档自动配座实际只保留最后一个票档的座位，是真实缺陷 |
| 108-124 | 按 `ticketCategoryId` 归集：`seat_id_list[cat]`（要 HDEL 的 id）、`seat_data_list[cat]`（要 HMSET 的 `id,json` 交替数组）；`seat.sellStatus = 2` 后 `cjson.encode` | 写入锁定的 value 已改状态 |
| 125-130 | 遍历票档 `HINCRBY remainHash cat -count` | 原子扣减（在脚本内，无并发问题） |
| 131-133 | `HDEL 未售hash(格式化 programId,cat) 所有 seatId`（`unpack`） | `unpack` 空表会报错，但此处必有元素 |
| 134-136 | `HMSET 锁定hash(格式化) seatId json ...` | 用模板 + `string.format` 拼 key，与 Java 端 `RedisKeyBuild` 拼法必须严格一致 |
| 137 | 返回 `{"code":0,"purchaseSeatList":[...]}` | Java 侧 `ProgramCacheCreateOrderData` 反序列化，`code!=0` 抛对应错误 |

**错误码映射**（`ticket-common/src/main/java/com/ticket/enums/BaseCode.java:111-131`）：40001 座位不存在 / 40002 座位已锁定 / 40003 座位已售卖 / 40004 座位已占用 / 40008 入参价格大于座位价 / 40010 票档不存在 / 40011 余票不足。

#### 5.3.2 `programDataResolution.lua`（V1/V2 补偿式写入，20 行）

| 行 | 代码 | 作用/注意 |
|---|---|---|
| 1-3 | 解析 `ticketCategoryList`/`delSeatList`/`addSeatDataList` | 三份 JSON |
| 5-10 | `HINCRBY remainHash cat increase_count`（可为负） | **无任何校验**，调用方 Java 已"读过"再做减法 ⇒ 超卖窗口 |
| 11-15 | `HDEL seatHashKeyDel unpack(seatIdList)` | 从源状态 hash 删 |
| 16-20 | `HMSET seatHashKeyAdd unpack(seatDataList)` | 写入目标状态 hash |

调用处 `ProgramOrderService.updateProgramCacheDataResolution` 传入 `keys = ["#"]`（占位），靠 ARGV 里带完整 key 名 ⇒ **KEYS 只有 1 个伪 key，脚本内 key 全部来自 ARGV**。这是"为了过 Redis 脚本 key 检查"的写法，任何集群/代理都会判定为"非声明 key"，不属于安全实践。

#### 5.3.3 `programSeat.lua`（座位图查询，25 行）

`KEYS[1..3]` = 未售/锁定/已售 三个 hash；依次 `HVALS` 合并成一个数组返回。目的：**一次脚本调用拿到 3 个 hash 的一致快照**（避免 3 次 HVALS 之间发生状态迁移导致同一座位出现两次或消失）。返回的是 JSON 字符串数组，Java 侧 `JSON.parseObject`，元素 >2000 时用 `parallelStream` 解析（`ProgramSeatCacheData`）。

#### 5.3.4 `programDel.lua`（删节目缓存，37 行）

`DEL` 节目/分组/演出时间/票档列表；然后对 3 个座位 hash + 余票 hash **用 `KEYS pattern` 扫出所有分片 key 再逐个 DEL**。问题：`KEYS` 在大 key 空间会阻塞 Redis，且集群模式不可用；`ProgramService.delRedisData` 传入的正是 `..._{programId}_*` 通配 key。

#### 5.3.5 `OrderProgramDataResolution.lua`（order 侧状态迁移，24 行）

入参：`KEYS[1]=orderStatus 数字`；`ARGV[1]=[{lockHashKey, unLockSeatIdList}]`；`ARGV[2]=[{seatHashKeyAdd, seatDataList}]`；`ARGV[3]=[{remainHashKey, ticketCategoryId, count}]`。

| 行 | 代码 | 作用 |
|---|---|---|
| 1 | `operate_order_status = tonumber(KEYS[1])` | 传入的是 `OrderStatus.getCode()`：2=CANCEL、3=PAY |
| 4-8 | 遍历 `ARGV[1]`：`HDEL 锁定hash unpack(unLockSeatIdList)` | 从"锁定"集合移除（PAY 与 CANCEL 都做） |
| 10-14 | 遍历 `ARGV[2]`：`HMSET seatHashKeyAdd unpack(seatDataList)` | PAY → 写"已售"hash（value `sellStatus=3`）；CANCEL → 写"未售"hash（`sellStatus=1`） |
| 16-23 | **仅当 `operate_order_status == 2`**：遍历 `ARGV[3]` `HINCRBY remain +count` | 取消才回补余票；支付不回补（下单已扣） |

⚠️ 该脚本**不校验当前状态**：重复消费同一 PAY 消息会重复 HMSET（幂等，因为只是覆盖），但若先 CANCEL 后 PAY（重复投递/乱序），座位会从"未售"被搬回"已售"且余票不回滚 —— 状态机在 Redis 侧没有 CAS 保护。

### 5.4 缓存与 DB 一致性方案

| 方向 | 机制 | 缺口 |
|---|---|---|
| Redis ← DB | 读时懒加载回填（座位 3 hash、余票、票档、节目、演出时间）；TTL=距开演秒数 | 回填时依据 DB 状态，若 DB 落后于 Redis（支付后 1s 内），会把"已售"读成"锁定/未售" |
| Redis 内部 | 单脚本内完成"校验+扣减+迁移"，避免中间态 | 脚本无版本号/无 CAS，乱序消息可破坏状态 |
| DB ← Redis（支付后） | 支付成功 → 1s 延迟队列 → `operateProgramData`：`update d_seat set sell_status=3` + `remain_number - N`（事务） | 消息丢失即永久不一致；无重试、无对账 |
| DB ← Redis（取消） | 取消只改 Redis，**不改 DB**（DB 本来就是未售，无需回滚） | 若支付后取消（异常退款路径），DB 已置已售但订单置已退单，DB 座位不会回滚 → 永久占用 |
| 全量纠偏 | 每日 23:00 `resetExecute` 把 DB 座位全置未售、余票置总量、清缓存 | 演示用；生产不可接受（会把真实已售座位重新放出） |
| 本地缓存失效 | Redis Stream `invalid_program` 广播 → 各实例 `delLocalCache` | 只覆盖"节目下架"；票档/座位变更不广播；Stream 无消费者组（broadcast）重启丢消息 |

### 5.5 防超卖 / 防重复下单 / 幂等键（真实实现，逐项）

| 目标 | 实际手段 | 是否可靠 |
|---|---|---|
| 防超卖（座位） | V3/V4：单 Lua 内 `HGET→校验→HDEL/HMSET` 原子完成；V1/V2：先读后写，**不可靠** | V3/V4 可靠 |
| 防超卖（不选座票档） | 单 Lua 内 `HGET remain → 比较 → HINCRBY -N` | 可靠 |
| 并发同座位争抢 | `@ServiceLock`/本地锁把"同一节目/票档"串行化（V2/V3/V4 按票档加锁，`ticketCategoryIdList.distinct().sorted()` 固定加锁顺序防死锁） | 可靠但吞吐受限；锁只在本服务实例群内生效 |
| 防重复下单（同一用户连点） | `@RepeatExecuteLimit(name=create_program_order, keys={userId, programId})`；切面实现：先查 `repeat_execute_flag:{lockName}` 是否 `SUCCESS_FLAG`，再本地锁 `tryLock`，再 Redisson **公平锁** `tryLock(0s)`，执行完后**只有 `durationTime>0` 才写 SUCCESS_FLAG** | **不可靠**：`ProgramOrderV1..V4` 均未设置 `durationTime`（默认 0L）⇒ 不写标记 ⇒ 仅"执行期互斥"，请求结束后重试可再次下单 |
| 幂等键 | **没有业务幂等键**（无 clientToken/requestId）；仅 `d_order.order_number` 唯一索引，而订单号每次请求重新生成 | **不可靠**；只能保证"同一条 Kafka 消息重复消费"不重复落库 |
| Kafka 重复消费 | `createMq` 的 `@RepeatExecuteLimit(orderNumber)` + `create()` 先 `selectOne(order_number)` 再 insert（唯一索引兜底） | 可靠（重复消费→ORDER_EXIST 被 catch） |
| 支付幂等 | `@ServiceLock(COMMON_PAY, orderNumber)` + `pay_bill` 状态校验；回调 `signVerify`+`dataVerify`+`pay_bill_status` 短路 | 可靠 |
| 回滚幂等 | 取消/回滚消息带 `@RepeatExecuteLimit(program_cache_reverse_mq, keys=programId)`（同样 durationTime=0，只是互斥） | 不可靠（同节目并发回滚会被串行化但重复投递不拦） |

证据：`ticket-redisson-framework/ticket-redisson-service-framework/ticket-repeat-execute-limit-framework/src/main/java/com/ticket/repeatexecutelimit/aspect/RepeatExecuteLimitAspect.java:47-91`、`.../annotion/RepeatExecuteLimit.java:32`、`ticket-service-lock-framework/.../ServiceLockAspect.java:40-67`、`ticket-common/.../core/RepeatExecuteLimitConstants.java`。

---

## 6. 延迟队列 / 超时关单 / 订单状态机

### 6.1 实现方式

- 框架：`ticket-service-delay-queue-framework`，基于 **Redisson `RBlockingQueue` + `RDelayedQueue`**。
  - 发送：`redissonClient.getBlockingQueue(topic)` → `getDelayedQueue(blockingQueue).offer(content, delay, unit)`。
  - 消费：`DelayQueueInitHandler` 在 `ApplicationStartedEvent` 时，为每个 `ConsumerTask` Bean 起 `isolationRegionCount` 个 `DelayConsumerQueue`，每个 `blockingQueue.take()` 后丢进业务线程池 `consumerTask.execute(content)`。
  - topic 分片：`{topic}-0 ... {topic}-N`，`isolationRegionCount` **生产/消费必须一致**（program=4、order=4，见 §1.1）。
- 两条业务 topic：

| topic（含 `ticket-` 前缀） | 生产方 | 延迟 | 消费方 | 内容 | 动作 |
|---|---|---|---|---|---|
| `ticket-d_delay_order_cancel_topic` | program（下单成功后立即发） | **10 分钟**（`ProgramOrderConstant.DELAY_ORDER_CANCEL_TIME=10, MINUTES`） | order（`DelayOrderCancelConsumer`） | `{orderNumber}` | `initiateCancel` → 仅未支付可取消 → DB 状态 2 + Redis 回收座位/余票 |
| `ticket-d_delay_operate_program_data_topic` | order（支付成功后发） | **1 秒**（`OrderConstant.DELAY_OPERATE_PROGRAM_DATA_TIME=1, SECONDS`） | program（`DelayOperateProgramDataConsumer`） | `{programId, seatIdList, ticketCategoryCountDtoList, sellStatus}` | `operateProgramData` → DB 座位置已售 + 余票扣减（事务，已售则抛错） |

- 可靠性缺陷（真实代码行为）：
  1. 无 ACK/重试/死信：`consumerTask.execute` 抛异常只 `log.error`，消息已从队列取出 → 丢失。
  2. 无持久化保障：Redisson 延迟队列依赖 Redis 内存，Redis 重启即丢全部未到期消息。
  3. 发送失败只 `log.error`（`DelayOrderCancelSend` catch 后不抛）⇒ 关单消息可能静默丢失，订单永久"未支付+库存锁定"，只能等每日重置。
  4. 消费端 `cancel` 有 `@RepeatExecuteLimit` + `@ServiceLock`，但 `durationTime=0`，重复投递会重复执行（第二次因状态已是 2 抛 `ORDER_CANCEL`，被外层的 `cancel` 事务回滚——实际不会再次回滚库存，只是日志报错）。

### 6.2 订单状态枚举

`ticket-common/src/main/java/com/ticket/enums/OrderStatus.java`：`NO_PAY(1,"未支付")`、`CANCEL(2,"已取消")`、`PAY(3,"已支付")`、`REFUND(4,"已退单")`。
支付单独立枚举 `PayBillStatus`：`NO_PAY(1)`、`CANCEL(2)`、`PAY(3)`、`REFUND(4)`（值相同但语义独立，两个表各自维护）。
座位 `SellStatus`：`NO_SOLD(1)`、`LOCK(2)`、`SOLD(3)`。

### 6.3 合法流转矩阵（以代码实际允许为准）

| 当前 \ 事件 | 用户取消 `/order/cancel` | 延迟队列超时 | 支付宝回调 success | `/order/pay/check` 查到 PAY | `/pay/refund` |
|---|---|---|---|---|---|
| **1 未支付** | → 2 ✅（`initiateCancel`） | → 2 ✅ | → 3 ✅（`updateOrderRelatedData`） | → 3 ✅ | —（pay 侧 1 不允许退） |
| **2 已取消** | ❌ 抛 `ORDER_CANCEL` | ❌ 抛 `ORDER_CANCEL` | → 4 ✅（异常补偿：调 pay 退款，成功才置 4） | → 4 ✅（同左，`payCheck` 分支） | ❌ 支付单非 PAY 状态被拒 |
| **3 已支付** | ❌ 抛 `ORDER_PAY` | ❌ | 抛 `ORDER_PAY` 被 catch（幂等返回 success） | 不动作（状态一致） | → 支付单 4；**订单表不变 3**（无人回写订单） |
| **4 已退单** | ❌ 抛 `ORDER_REFUND` | ❌ | 抛 `ORDER_REFUND` 被 catch | 不动作 | ❌ |

强制约束点：
- `OrderService.updateOrderRelatedData` 只接受 `CANCEL`/`PAY` 两种目标状态，且 `checkOrderStatus` 会在订单已是 2/3/4 时抛异常 ⇒ **正常的 1→2、1→3 才被允许**。
- `REFUND(4)` 只通过 `orderMapper.update(...)` 直接写，**绕过 `checkOrderStatus`**（在 `payCheck` 与 `alipayNotify` 的"已取消订单收到钱"分支）⇒ 实际流转是 `2 → 4`。
- **没有 `3 → 4` 的代码路径**：`/pay/refund` 成功只改 `pay_bill`，不回写 `d_order`。这是严重缺口（用户退款后订单仍显示"已支付"）。

### 6.4 证据

`ticket-services/ticket-order-service/src/main/java/com/ticket/service/OrderService.java:173-176,219-283,286-346,351-419,611-624`、`.../delayconsumer/DelayOrderCancelConsumer.java`、`ticket-services/ticket-program-service/.../delaysend/DelayOrderCancelSend.java`、`.../delayconsumer/DelayOperateProgramDataConsumer.java`、`ticket-redisson-framework/ticket-service-delay-queue-framework/src/main/java/com/ticket/event/DelayQueueInitHandler.java`、`.../core/DelayConsumerQueue.java`。

---

## 7. 支付

### 7.1 支付单 / 退款单

见 §2.5。要点：`out_order_no` 唯一；`pay_number`、`trade_number` 字段存在但代码从不写入（三方交易号丢失，事后对账只能靠支付宝单号反查）；`pay_scene` 恒为 `"生产"`。

### 7.2 下单参数

`POST /pay/common/pay`（Feign `PayClient.commonPay`），入参 `PayDto`：`platform`(1 小程序/2 H5/3 pc/4 app)、`orderNumber`、`subject`、`price`、`channel`(`alipay`/`wx`)、`payBillType`、`notifyUrl`、`returnUrl`。

转成支付宝 `AlipayTradePagePayRequest`（电脑网站支付）：
```
notify_url=PayDto.notifyUrl, return_url=PayDto.returnUrl
bizContent: out_trade_no=orderNumber, total_amount=price,
            subject=subject, product_code="FAST_INSTANT_TRADE_PAY"
alipayClient.pageExecute(request,"POST") → 返回 HTML form
```
支付服务落 `d_pay_bill`：`pay_bill_status=1(未支付)`、`pay_time=now`（语义错误：未支付却写支付时间）、`pay_scene="生产"`。

渠道适配：`PayStrategyContext` + `PayStrategyHandler`（`pay/signVerify/dataVerify/queryTrade/refund/getChannel`），启动时由 `PayStrategyInitHandler` 扫全部 `PayStrategyHandler` Bean 注册；当前只有 `alipay` 一个实现（`wx` 枚举存在但无实现 → `PAY_STRATEGY_NOT_EXIST`）。

### 7.3 回调链路与验签

```
支付宝 → 网关 /ticket/order/order/alipay/notify → order.alipayNotify(HttpServletRequest)
  body 是 form-urlencoded，由 CustomizeRequestWrapper 缓存后 StringUtil.convertQueryStringToMap 解析
  1. 取 out_trade_no，空 → "failure"
  2. Redisson 锁 update_order_status_lock:{outTradeNo}
  3. 查订单；不存在 → ORDER_NOT_EXIST（返回非 success → 支付宝重试）
  4. 订单=已取消 → 立即全额退款（payClient.refund，reason="延迟订单关闭"），
     退款成功才把订单置 4，返回 "success"（不再走验签！注意：此分支未验签即退款，安全性依赖订单号不可猜）
  5. 否则 payClient.notify(NotifyDto{channel="alipay", params})
     pay.notify:
       a. payStrategyHandler.signVerify(params)：AlipaySignature.rsaCheckV1(params, 支付宝公钥, UTF-8, RSA2)
          失败 → payResult="failure"
       b. 查 pay_bill（out_order_no=out_trade_no），空 → failure
       c. pay_bill_status ∈ {3,2,4} → 直接返回 success（幂等短路，不再处理）
       d. dataVerify：
            total_amount == pay_bill.pay_amount
            seller_id == alipay.sellerId
            app_id == alipay.appId
            trade_status == "TRADE_SUCCESS"
          任一失败 → failure
       e. update pay_bill set pay_bill_status=3
       f. 返回 {outTradeNo, payResult="success"}
  6. payResult=="success" → orderService.updateOrderRelatedData(orderNumber, PAY)
       订单+明细 status=3, pay_order_time=now
       Lua: 锁定hash → 已售hash（sellStatus=3）
       发 1s 延迟消息更新 DB 座位/余票
     若此处抛异常（如订单已被并发改成 PAY）→ catch 后仅 log.warn
  7. 返回 "success"
```

- **验签算法**：RSA2（`AlipayConstants.SIGN_TYPE_RSA2`）、`rsaCheckV1`、字符集 UTF-8；公钥来自 `alipay.alipayPublicKey` 配置（明文）。
- **幂等三层**：order 侧 Redisson 锁（防并发）、`order_status` 校验（状态已终态则抛异常被吞）、pay 侧 `pay_bill_status` 短路（返回 success 让支付宝停止重试）。
- **安全缺口**：步骤 4（订单已取消 → 直接退款）在验签之前，虽然退款走的是支付宝侧订单号，攻击面是"构造 form 触发对任意已取消订单退款"（金额=订单金额，无资金损失但可被刷）；且 `StringUtil.convertQueryStringToMap` 解析的 `params` 未做空值校验（`params.get("total_amount")` 为 null 时 `new BigDecimal(null)` 会 NPE，被 `notify` 外层 500 吞掉）。
- **`trade_number`/`pay_number` 未落库**：回调里支付宝 `trade_no` 完全没用。

### 7.4 退款

```
POST /pay/refund  RefundDto{orderNumber, amount, channel, reason}
  1. 查 pay_bill by out_order_no；不存在 → PAY_BILL_NOT_EXIST
  2. pay_bill_status != 3 → PAY_BILL_IS_NOT_PAY_STATUS
  3. amount > pay_amount → REFUND_AMOUNT_GREATER_THAN_PAY_AMOUNT
  4. AlipayTradeRefundRequest{out_trade_no, refund_amount, refund_reason}
  5. 成功 → pay_bill.pay_bill_status=4 + insert d_refund_bill(refund_status=2, refund_time=now, reason)
     失败 → 抛 TicketFrameException(refundResult.message)
```
问题：
- **无分布式锁、无幂等键**（`RefundDto` 无 requestId），并发双击两次退款：第一次改 `pay_bill=4`，第二次在第 2 步被拒（依赖状态），勉强幂等；但若第一次"支付宝退款成功、DB 提交前进程崩溃" → 重复退款风险（无 `refund_bill` 预占/状态机）。
- `d_refund_bill.out_order_no` 唯一 ⇒ 不支持部分多次退款，与 `amount` 允许小于支付额矛盾。
- 退款后**不回写订单状态**（§6.3），也不回补库存/释放座位。

### 7.5 对账

**没有对账实现。** 只有：
- `POST /pay/trade/check`（`PayService.tradeCheck`）：单笔调 `AlipayTradeQuery`，比对金额与状态，不一致则回写 `pay_bill`；
- `POST /order/pay/check`（`OrderService.payCheck`）：前端轮询入口，内部读 pay 的 tradeCheck 并按结果改订单状态；
- `POST /pay/detail`：查本地账单。
无定时批量对账、无支付宝账单下载（`AlipayDataDataserviceBillDownloadurlQuery`）、无差异表、无补偿队列。注释里"pro 版本加了消息对账"也侧面证明本仓库没有。

---

## 8. HTTP 接口清单

> 鉴权：三个服务**均无 Spring Security / 拦截器鉴权**。用户身份来自网关注入的请求头 `userId`、`code`，由 `BaseParameterFilter` 写入 `BaseParameterHolder`+MDC（`ticket-spring-cloud-framework/ticket-service-component/src/main/java/com/ticket/filter/BaseParameterFilter.java`）。`POST /order/create`、`/program/order/create/*` 等交易接口的 `userId` 直接取自**请求体**（`ProgramOrderCreateDto.userId`），不经网关校验 ⇒ 可伪造（重写必须改为从登录态取值）。

### 8.1 program-service（前缀 `/program`）

| 方法 | 路径（服务内） | 入参 | 出参 | 说明/鉴权 |
|---|---|---|---|---|
| POST | `/program/add` | `ProgramAddDto`：programGroupId/prime/areaId/programCategoryId/parentProgramCategoryId/title/actor/place/itemPicture/preSell/detail/限购/退款规则/是否选座/highHeat/issueTime… | `Long`(节目 id) | 管理端，无鉴权 |
| POST | `/program/search` | `ProgramSearchDto`(extends ProgramPageListDto)：areaId/parentProgramCategoryId/programCategoryId/timeType(0-5)/startDateTime/endDateTime/type(1-4)/pageNumber/pageSize + `content` | `PageVo<ProgramListVo>` | ES 搜索+高亮 title/actor |
| POST | `/program/home/list` | `ProgramListDto`：areaId、`parentProgramCategoryIds`(≤4) | `List<ProgramHomeVo>{categoryId,categoryName,programListVoList}` | ES 优先，DB 回退 |
| POST | `/program/page` | `ProgramPageListDto` | `PageVo<ProgramListVo>` | ES 优先，DB 回退 |
| POST | `/program/recommend/list` | `ProgramRecommendListDto`：areaId/parentProgramCategoryId/programId（三者不可全空） | `List<ProgramListVo>` | ES `Math.random()` 排序取 10 |
| POST | `/program/detail` | `ProgramGetDto{id}` | `ProgramVo` | Redis 缓存路径（V0） |
| POST | `/program/detail/v1` | 同上 | `ProgramVo` | 同 detail（代码完全相同） |
| POST | `/program/detail/v2` | 同上 | `ProgramVo` | 多级缓存路径（实际使用） |
| POST | `/program/invalid` | `ProgramInvalidDto{id}` | `Boolean` | 下架：改状态+删 Redis+Stream 广播+删 ES |
| POST | `/program/local/detail` | `ProgramGetDto{id}` | `ProgramVo` | 直接读本地缓存（排障用） |
| POST | `/program/reset/execute` | `ProgramResetExecuteDto{programId}` | `Boolean` | 运维：重置库存/座位/缓存 |
| POST | `/program/category/select/all` | 无 | `List<ProgramCategoryVo>` | 分类 |
| POST | `/program/category/selectByType` | `ProgramCategoryDto{type}` | `List<ProgramCategoryVo>` | |
| POST | `/program/category/selectByParentProgramCategoryId` | `ParentProgramCategoryDto{parentProgramCategoryId}` | `List<ProgramCategoryVo>` | |
| POST | `/program/category/save/batch` | `List<ProgramCategoryAddDto>` | `Void` | 写锁 `all` |
| POST | `/program/show/time/add` | `ProgramShowTimeAddDto` | `Long` | |
| POST | `/seat/add` | `SeatAddDto{programId,ticketCategoryId,rowCode,colCode,seatType,price}` | `Long` | 同排同列重复→SEAT_IS_EXIST |
| POST | `/seat/batch/add` | `SeatBatchAddDto{programId, list[{ticketCategoryId,price,count}]}` | `Boolean` | 每行固定 10 列 |
| POST | `/seat/relate/info` | `SeatListDto{programId}` | `SeatRelateInfoVo{programId,place,showTime,showWeekTime,priceList,seatVoMap}` | 选座图 |
| POST | `/ticket/category/add` | `TicketCategoryAddDto{programId,introduce,price,totalNumber,remainNumber}` | `Long` | |
| POST | `/ticket/category/detail` | `TicketCategoryDto{id}` | `TicketCategoryDetailVo` | |
| POST | `/ticket/category/select/list/by/program` | `TicketCategoryListByProgramDto{programId}` | `List<TicketCategoryDetailVo>` | Feign 被 ProgramClient 调用 |
| POST | `/program/order/create/v1..v4` | `ProgramOrderCreateDto{programId,userId,ticketUserIdList,seatDtoList,ticketCategoryId,ticketCount}` | `String`(订单号) | 交易核心，V4 在用 |
| POST | `/test/test`、`/test/reset` | `TestDto`/`TestSendDto` | `Void`/`Boolean` | 测试残留，生产暴露 |

### 8.2 order-service（前缀 `/order`）

| 方法 | 路径 | 入参 | 出参 | 说明 |
|---|---|---|---|---|
| POST | `/order/create` | `OrderCreateDto{orderNumber,programId,programItemPicture,userId,programTitle,programPlace,programShowTime,programPermitChooseSeat,distributionMode,takeTicketMode,orderPrice,createOrderTime,orderTicketUserCreateDtoList}` | `String` | 仅供 program 内部调用（Feign/MQ） |
| POST | `/order/pay` | `OrderPayDto{platform,orderNumber,subject,price,channel,payBillType}` | `String`(支付宝 HTML) | 价格必须==订单价 |
| POST | `/order/pay/check` | `OrderPayCheckDto{orderNumber,payChannelType}` | `OrderPayCheckVo` | 前端轮询 |
| POST | `/order/alipay/notify` | form 参数（HttpServletRequest） | `String`(success/failure) | 支付宝异步回调 |
| POST | `/order/select/list` | `OrderListDto{userId}` | `List<OrderListVo>` | 按 userId 查（分片键含 user_id，可定位） |
| POST | `/order/get` | `OrderGetDto{orderNumber}` | `OrderGetVo` | 聚合订单+明细+用户+购票人（3 次 RPC） |
| POST | `/order/account/order/count` | `AccountOrderCountDto{userId,programId}` | `AccountOrderCountVo{count}` | 内部 |
| POST | `/order/get/cache` | `OrderGetDto{orderNumber}` | `String` | 读 `order_mq` 缓存（V4 落库确认） |
| POST | `/order/cancel` | `OrderCancelDto{orderNumber}` | `Boolean` | 仅未支付可取消 |

### 8.3 pay-service（前缀 `/pay`）

| 方法 | 路径 | 入参 | 出参 | 说明 |
|---|---|---|---|---|
| POST | `/pay/common/pay` | `PayDto`(见 §7.2) | `String`(支付宝 HTML) | 内部 |
| POST | `/pay/notify` | `NotifyDto{channel,params}` | `NotifyVo{outTradeNo,payResult}` | 内部，被 order 调用 |
| POST | `/pay/trade/check` | `TradeCheckDto{outTradeNo,channel}` | `TradeCheckVo{success,payBillStatus,outTradeNo,totalAmount}` | 主动查渠道 |
| POST | `/pay/refund` | `RefundDto{orderNumber,amount,channel,reason}` | `String`(outOrderNo) | 无鉴权，可直接调 |
| POST | `/pay/detail` | `PayBillDto{orderNumber}` | `PayBillVo` | |

---

## 9. Feign 接口清单

| Feign 接口 | 目标服务 | 方法 | 使用方 | 备注 |
|---|---|---|---|---|
| `com.ticket.client.OrderClient` | `ticket-order-service` | `POST /order/create`、`POST /order/account/order/count` | program | fallback `OrderClientFallback` |
| `com.ticket.client.PayClient` | `ticket-pay-service` | `POST /pay/common/pay`、`/pay/notify`、`/pay/trade/check`、`/pay/refund` | order | fallback `PayClientFallback` |
| `com.ticket.client.ProgramClient` | `ticket-program-service` | `POST /ticket/category/select/list/by/program` | （本链路未使用，其他服务用） | fallback |
| `com.ticket.client.UserClient` | `ticket-user-service` | `GET/list` 购票人列表、`getUserAndTicketUserList` | program（预热/校验）、order（订单详情） | 本链路依赖 |
| `com.ticket.client.BaseDataClient` | `ticket-base-data-service` | `getById`/`selectByIdList` 地区 | program（详情/列表补 areaName） | 本链路依赖 |

调用关系图：`program → order → pay`（链式），`program → user/base-data`。**没有反向调用，也没有服务间事务补偿**。Feign 配置：`feign.okhttp.enabled=true`、请求/响应压缩、`feign.hystrix.enabled=true`（但未见 Hystrix 依赖/熔断实现，`feign.sentinel.enabled=false`）。

---

## 10. 公共框架能力（概述）

| 模块 | 关键类 | 能力 | 用法 |
|---|---|---|---|
| `ticket-elasticsearch-framework` | `BusinessEsHandle`、`BusinessEsAutoConfig`、`EsDataQueryDto/EsDocumentMappingDto/EsGeoPointDto` | 索引创建/删除/检查、单文档增删、条件查询、分页查询(`queryPage`)、`searchAfter` 深分页、geo 查询、原始 `SearchSourceBuilder` 查询（`executeQuery`，支持高亮与自定义排序） | `businessEsHandle.queryPage("{prefix}-program", "program", queryDtos, pageNo, pageSize, ProgramListVo.class)`；索引名 `ticket-program`，type `program`（ES7 单 type） |
| `ticket-id-generator-framework` | `UidGenerator`(接口)/`CachedUidGenerator`/`DefaultUidGenerator`、`SnowflakeIdGenerator`、`WorkAndDataCenterIdHandler` | 雪花 ID（RingBuffer 预生成）、**订单号基因法** `getOrderNumber(userId, tableCount)`、datacenter/worker 基于 Redis/MAC 分配、`parseIdTimestamp` | 所有表 id 用 `uidGenerator.getUid()`；订单号用 `getOrderNumber(userId, 4)` |
| `ticket-thread-pool-framework` | `BusinessThreadPool`、`BaseThreadPool`、`ThreadPoolRejectedExecutionHandler`、`RequestParamContextFilter` | 全局业务线程池：core=`CPU+1`、max=`CPU/0.2`、队列 600 ArrayBlockingQueue、拒绝策略 Abort、任务包装透传 ThreadLocal 上下文 | `BusinessThreadPool.execute(() -> ...)`；用于缓存预热、ES 初始化、定时任务 |
| `ticket-redisson-framework` | `@ServiceLock`/`ServiceLockAspect`/`ServiceLockTool`/`ManageLocker`（Reentrant/Fair/Read/Write）、`@RepeatExecuteLimit`/`RepeatExecuteLimitAspect`、`LocalLockCache`、延迟队列（`DelayQueueContext`/`DelayConsumerQueue`/`ConsumerTask`）、布隆过滤器 `BloomFilterHandler` | 分布式锁（AOP 注解，SpEL 拼 key，超时策略 FAIL/自定义）、防重复执行（本地锁+公平分布式锁+可选 SUCCESS_FLAG）、Caffeine 本地锁缓存、Redisson 延迟队列多分区、RBloomFilter 封装 | 见 §5.5/§6.1 |
| `ticket-redis-tool-framework` | `RedisCache`/`RedisCacheImpl`（128 个方法，覆盖 String/Hash/List/Set/ZSet/Stream）、`RedisKeyManage` 枚举（全部 key 集中管理）、`RedisKeyBuild`（统一加 `ticket-` 前缀）、`RedisStreamPushHandler`/`RedisStreamListener` | 类型安全的 Redis 封装（JSON 序列化）、缓存三件套（`get(key,clazz,supplier,ttl,unit)` 空值穿透保护）、Redis Stream 广播/消费组两种模式、延迟队列的 key 命名规范 | `redisCache.get(RedisKeyBuild.createRedisKey(RedisKeyManage.PROGRAM, id), ProgramVo.class, () -> 回源(), ttl, SECONDS)` |
| `ticket-common` | `ApiResponse`、`BaseCode`(1000+ 错误码)、各枚举、`TicketFrameException`、`BaseParameterHolder`、`RsaSignTool/RsaTool`、`DateUtils`、`StringUtil` | 统一响应/错误码/枚举/异常/线程上下文/RSA 工具 | 全链路 |
| `ticket-spring-cloud-framework` | `BaseTableData`(createTime/editTime/status 自动填充)、`MybatisPlusMetaObjectHandler`、`PageUtil/PageVo`、`DefaultExceptionHandler`、`DatabaseOrderComplexGeneArithmetic`/`TableOrderComplexGeneArithmetic`、灰度负载均衡、`BaseParameterFilter` | 分页/表公共字段/分片算法/异常统一处理/灰度路由/请求头透传 | 见 §1、§2 |
| `ticket-spring-cloud-framework/ticket-service-initialize` | `AbstractApplicationPostConstructHandler` + `CompositeContainer`/`AbstractComposite` | 启动初始化顺序编排（`executeParentOrder/Tier/Order` 三级排序）与"组合校验链"（责任链按 type 注册） | 程序初始化（§3.2）与下单前置校验链（`PROGRAM_ORDER_CREATE_CHECK` → 参数检查 tier1 / 节目+用户 tier2） |

---

## 11. 关键伪代码汇总（重写参考）

### 11.1 节目详情多级缓存（standard 模式，可复用）

```text
getById(programId, ttl, unit):
  v = redis.get(key(programId))                       # L2
  if v: return v
  lock = redisson.reentrant("d_get_program_lock", programId)   # 防击穿
  lock.lock()
  try:
     return redis.get(key, ProgramVo.class,
                      supplier = () -> 查 DB + Feign 补 areaName,   # L3 回源
                      ttl, unit)
  finally: lock.unlock()

getByIdMultipleCache(programId, showTime):
  return caffeine.get(key(programId), k -> getById(programId, 距开演秒, SECONDS))  # L1
```

### 11.2 座位图查询（Lua 一致快照）

```text
relateInfo(programId):
  programVo = redis(L2) 优先，缺失则 detail() 回源
  showTime  = 演出时间服务(本地→Redis→DB)
  seats = []
  for c in 该节目票档:
      seats += selectSeatResolution(programId, c.id, ttl)   # Lua programSeat.lua：3 hash 的 HVALS 合并
  if programVo.permitChooseSeat == 0: 抛"节目不允许选座"
  按 price 分组返回 {priceList, seatVoMap}
```

### 11.3 取消/回滚（两侧对称）

```text
# order 侧
cancel(orderNumber):
  @RepeatExecuteLimit(cancel_program_order, orderNumber) + @ServiceLock(update_order_status_lock, orderNumber)
  @Transactional
  updateOrderRelatedData(orderNumber, CANCEL):
      order = 查单; checkOrderStatus(order)                 # 只允许 1
      update d_order/order_ticket_user: status=2, cancel_order_time=now
      DECRBY account_order_count(userId,programId) -N
      seats = 从"锁定 hash" multiGet(seatIds by ticketCategory)
      ARGV = [{lockHashKey, seatIds}], [{noSoldHashKey, seats(sellStatus=1)}], [{remainHashKey, cat, N}]
      Lua OrderProgramDataResolution(KEYS=[2], ARGV)         # 座位回未售 + 余票 +N
```

---

## 12. "分层杂乱"的具体点与重写建议（条目化）

> 每条给出"现象 + 证据 + 影响 + 重写建议"。

1. **网关路径把服务名当第一段，Controller 又自带业务前缀** → 对外 `/ticket/order/order/alipay/notify`、`/ticket/pay/pay/common/pay`。
   证据：`ticket-gateway-service/.../application-pro.yml`（`Path=/ticket/order/**` + `StripPrefix=2`）、`OrderController @RequestMapping("/order")`。
   影响：URL 冗余、回调地址难以对外解释、前端/第三方配置易错。
   **建议**：网关统一 `/api/{domain}/**` 并 `StripPrefix=1`，Controller 只保留资源路径（如 `POST /api/order/{orderNo}/pay`）。

2. **交易核心逻辑散在三个服务，且是链式同步 RPC**：库存扣减在 program，订单落库在 order，支付单在 pay，`program→order→pay` 逐层 Feign；无 Saga/TCC/事务消息。
   影响：任一层超时都产生"半成品"（库存已扣无订单 / 有订单无支付单），当前靠异常日志 + 人工。
   **建议**：合并为单一交易域服务（或至少 program 只做"库存服务"，下单编排放到 order），用本地事务 + 事务性 Outbox + 状态机驱动，禁止跨服务同步链。

3. **库存双写、DB 只是"最终副本"**：Redis 3 个座位 hash + 余票 hash 是事实来源；DB `d_seat.sell_status`/`remain_number` 由 1 秒延迟队列异步更新，且无重试。
   证据：`OrderService.updateProgramRelatedDataResolution:483-490`、`ProgramService.operateProgramData:625-659`、`DelayOperateProgramDataSend`。
   影响：DB 可能永久落后；缓存未命中回填会把 DB 的旧状态写回 Redis（复活已售座位）。
   **建议**：库存以 DB 行级乐观锁（`update ... where remain_number>=N`）或独立库存服务为权威，Redis 仅作缓存/预扣；支付成功后同步（或可靠消息）落库，并加对账任务；缓存回填禁止用于"库存类"数据。

4. **四套下单版本 + 两套扣减实现并存，规则已漂移**：V1/V2 的 Java 校验（`parameterPrice > databasePrice`、`SeatMatch` 跨排兜底）与 V3/V4 的 Lua 校验（累计比较、只找同排连续、没有跨排兜底）**不是同一套语义**。
   证据：`ProgramOrderService.create:140-179` vs `lua/programDataCreateOrderResolution.lua:41-107`；`SeatMatch.findAdjacentSeatVos` 有"同列连续→随机"兜底，Lua 没有。
   影响：不同版本客户端行为不一致，压测/线上问题无法复现。
   **建议**：只保留一份"库存预占"用例，用同一段原子脚本/同一段领域逻辑；删除历史版本端点。

5. **`@RepeatExecuteLimit` 被误当幂等**：默认 `durationTime=0`，切面只做互斥不写标记 ⇒ 用户重试仍可重复下单；真正兜底只有 `order_number` 唯一索引，而订单号每请求新生成。
   证据：`RepeatExecuteLimitAspect:56-80`、`RepeatExecuteLimit.durationTime() default 0`、四个策略类均未配置 `durationTime`。
   影响：**重复下单**（用户连点/网关重试）→ 一库存二单。
   **建议**：引入客户端幂等键 `clientToken`（前端生成 UUID），服务端 `Redis SETNX(clientToken) + DB 唯一索引` 双保险；幂等窗口内返回同一订单号。

6. **状态机用异常做控制流**：`checkOrderStatus` 抛 `ORDER_PAY/ORDER_CANCEL/ORDER_REFUND`，`alipayNotify`/`payCheck` catch 后只 `log.warn`；`REFUND` 直接 `update` 绕过校验。
   证据：`OrderService:286-346,406-419,240-249`。
   影响：状态非法/并发冲突被静默吞掉，问题不可观测；`3→4` 无路径（退款后订单仍"已支付"）。
   **建议**：显式状态机（枚举 + 允许迁移表 + `UPDATE ... WHERE order_status = 期望前态` 的 CAS 更新），非法迁移返回业务错误并打点；退款成功必须回写订单状态并释放/标记座位。

7. **每日 23:00 "演示重置"混在生产代码里**：program 侧任务会真实执行——逐节目把座位置未售、余票置总量、删缓存、续期演出时间、重建 ES 索引（`ProgramDataTask` 已由 `@EnableScheduling` 启用）；order 侧同类任务因缺 `@EnableScheduling` 是死代码。
   证据：`ProgramDataTask:39-59`、`OrderDataTask`、`ProgramShowTimeRenewal`（注释"此方法用来更新演示项目的数据"）、`OrderApplication.java`（无 `@EnableScheduling`）。
   影响：任何误触发都会造成数据灾难；也让"对账/补偿"缺位被掩盖。
   **建议**：演示逻辑移出生产包（profile/独立 job），生产只保留对账补偿与 ES 增量同步。

8. **分片键与查询模式不匹配**：`d_program` 按 `id` 分片，但首页/搜索按 `parent_program_category_id`、`area_id`、`show_day_time` 过滤（必然全路由 4 表 + `union all limit`）；`d_ticket_category` 按 `program_id` 分片，但 `batchUpdateRemainNumber` 用 `id` 更新（无 program_id 条件时也会全路由，代码里补了 program_id）。
   证据：`shardingsphere-program-local.yaml`、`mapper/ProgramMapper.xml:22-44`、`TicketCategoryMapper.xml:39-47`。
   影响：带 `union` 的列表 SQL 无法分页正确/性能差；ES 才是真正的列表入口，DB 只是兜底。
   **建议**：列表/搜索完全走 ES（或宽表），DB 按 `program_id` 聚簇；余票表增加 `(program_id, id)` 主键顺序；明确"哪些查询必须带分片键"。

9. **基因法硬编码分片数**：`getOrderNumber(userId, 4)` 的低 2 位写死 4 表；库路由用 `String.hashCode("00"/"01"...)`，无法平滑扩容；pay 侧又用另一种字符串哈希，跨服务不可互推。
   证据：`SnowflakeIdGenerator.getOrderNumber:162-170`、`DatabaseOrderComplexGeneArithmetic:80-95`、`shardingsphere-pay-*.yaml:43-55`。
   影响：扩容必须停机迁移；pay 无法按 order 的分片规则定位。
   **建议**：统一"订单号 → (库,表)"的纯函数并版本化；pay 分片键改为 `order_number` 数值或与 order 对齐；预留 2 位分片位并设计扩容位图。

10. **Lua 与 Redis 用法不规范**：`KEYS[2]/KEYS[3]` 传的是含 `%s` 的模板（真实 key 在 ARGV 里 format）；`programDataResolution.lua` 用 `KEYS=["#"]` 占位；`programDel.lua` 使用 `KEYS` 命令扫 key；`unpack` 空表会报错。
    证据：`ProgramOrderService.createOrderOperateProgramCacheResolution:249-255`、`lua/programDataResolution.lua`、`lua/programDel.lua:13-33`。
    影响：Redis Cluster/Proxy 下不可用；`KEYS` 阻塞；脚本可维护性差。
    **建议**：脚本只接受真实 key（用 `{programId}` hash tag 保证同槽）；删除用 `SCAN`+`UNLINK`；脚本参数 schema 化、错误码集中定义。

11. **多级缓存实现复制粘贴 5 份**（Program/ProgramGroup/ProgramCategory/ProgramShowTime/TicketCategory 各自一个 Caffeine 类，TTL 计算逻辑几乎相同且单位混用：`LocalCacheProgram` 用毫秒、`LocalCacheProgramShowTime` 用秒）。
    证据：`service/cache/local/*.java`。
    **建议**：抽 1 个 `LocalCache<K,V>` 模板 + TTL 策略函数；本地缓存统一由广播失效（Caffeine + Redis Pub/Sub 或 Spring Cache 抽象）。

12. **运维/测试接口与业务接口同端口暴露且无鉴权**：`/program/reset/execute`、`/program/invalid`、`/test/*`、`/order/get/cache`、`/pay/refund` 均可直连。
    **建议**：拆管理端（独立服务/端口 + 鉴权 + 审计）；交易接口强制登录态 + 权限校验。

13. **配置中明文敏感信息**：MySQL 口令（pro 环境 `root/qazxsw890`）、支付宝商户私钥、`jasypt.encryptor.password` 全部明文在 yml/git。
    证据：`shardingsphere-{program,order,pay}-pro.yaml`、`ticket-pay-service/src/main/resources/application.yml:110-116`。
    **建议**：全部改环境变量/KMS；密钥轮换；git 历史清理。

14. **日志打印全量敏感数据**：`BaseParameterFilter` 打印完整 requestBody（含购票人证件信息）、`PayService.notify` 打印回调全参数、`alipayNotify` 打印回调参数。
    **建议**：日志脱敏组件（证件/手机号/邮箱/姓名），回调参数只打订单号+状态。

15. **异常与错误码混乱**：Lua 用 40001 表示"座位不存在"但同时表示"不在未售集合"；`TicketFrameException(payResponse)` 直接把 RPC 响应当异常；`BaseCode` 1000+ 枚举无分层。
    **建议**：错误码按域分段（库存/订单/支付/风控），对外统一 `code+message+traceId`，内部保留 cause。
16. **无"支付后库存回滚"路径**：正常退款（`/pay/refund`）不释放座位、不回补余票、不改订单状态（§6.3/§7.4）。
    **建议**：退款成功后触发 `order → program` 的"释放库存"命令（幂等），并把订单置 4；同时支持部分退款与多次退款（`refund_bill` 去掉 `out_order_no` 唯一键，改 `(out_order_no, refund_no)`）。

### 12.1 重写目标模型建议（与原表映射）

| 原表 | 建议新模型 | 理由 |
|---|---|---|
| `d_program` + `d_program_show_time` + `d_program_group` | `program`、`program_session`（一场一行）、`program_group` | 一个节目多场次是常态；原模型 1 节目 1 show_time 靠"顺延"糊弄 |
| `d_ticket_category` + `d_seat` | `ticket_sku`（票档）、`seat`（物理座）、`seat_allocation`（座位↔场次↔票档） | 座位状态应挂"场次"而非"节目"，原模型换场次要重置 |
| Redis 4 个 hash | `stock`（可售量，DB 行级乐观锁）+ Redis 仅做热点缓存/预扣；预扣记录 `stock_reservation`（orderNo, sku, qty, expireAt） | 可对账、可补偿、可重放 |
| `d_order` + `d_order_ticket_user` | `order` + `order_item` + `order_seat`（实名一票一行）+ `order_status_log` | 状态可追溯；支持退票/改签 |
| `d_pay_bill` + `d_refund_bill` | `payment`（含渠道交易号）+ `refund`（支持多次/部分）+ `payment_callback_log`（原始报文，幂等键唯一） | 对账与幂等必需 |
| 延迟队列 | 延迟消息表（outbox）+ 定时扫描（或用 MQ 延迟消息 + 消费幂等） | 可重试、可观测、Redis 故障不丢 |

---

## 13. 证据索引（按主题）

| 主题 | 文件 |
|---|---|
| 服务配置 | `ticket-services/ticket-{program,order,pay}-service/src/main/resources/application.yml`；order 的 `application-local.yml`/`application-pro.yml` |
| 分片 | `.../shardingsphere-{program,order,pay}-{local,pro}.yaml`；`ticket-spring-cloud-framework/ticket-service-common/src/main/java/com/ticket/shardingsphere/*.java` |
| 日志 | `.../log4j2.xml`（三份）；`ticket-common/src/main/java/com/ticket/log4j/TicketJsonLayout.java` |
| 下单四版本 | `ticket-services/ticket-program-service/src/main/java/com/ticket/service/strategy/**`；`service/ProgramOrderService.java` |
| 库存 Lua | `ticket-services/ticket-program-service/src/main/resources/lua/{programDataCreateOrderResolution,programDataResolution,programSeat,programDel}.lua`；`ticket-services/ticket-order-service/src/main/resources/lua/OrderProgramDataResolution.lua` |
| 缓存 | `ticket-services/ticket-program-service/src/main/java/com/ticket/service/cache/local/*.java`；`service/ProgramService.java`；`service/TicketCategoryService.java`；`service/SeatService.java` |
| ES | `service/es/ProgramEs.java`；`service/init/ProgramElasticsearchInitData.java`；`ticket-elasticsearch-framework/src/main/java/com/ticket/util/BusinessEsHandle.java` |
| 延迟队列 | `ticket-redisson-framework/ticket-service-delay-queue-framework/**`；`ticket-services/ticket-order-service/.../delayconsumer/DelayOrderCancelConsumer.java`；`.../delaysend/DelayOperateProgramDataSend.java` |
| 订单 | `ticket-services/ticket-order-service/src/main/java/com/ticket/service/OrderService.java`；`.../kafka/CreateOrderConsumer.java`；`.../mapper/*.xml` |
| 支付 | `ticket-services/ticket-pay-service/src/main/java/com/ticket/service/PayService.java`；`.../pay/alipay/AlipayStrategyHandler.java`；`.../pay/PayAutoConfig.java` |
| 锁/幂等 | `ticket-redisson-framework/ticket-redisson-service-framework/{ticket-service-lock-framework,ticket-repeat-execute-limit-framework}/**` |
| Redis 封装 | `ticket-redis-tool-framework/ticket-redis-framework/src/main/java/com/ticket/{core/RedisKeyManage,redis/RedisCache,redis/RedisCacheImpl,redis/RedisKeyBuild}.java` |
| ID 生成 | `ticket-id-generator-framework/src/main/java/com/ticket/toolkit/SnowflakeIdGenerator.java`；`.../com/baidu/fsg/uid/**` |
| DDL | `sql/cloud/ticket_program_{0,1}.sql`、`ticket_order_{0,1}.sql`、`ticket_pay_{0,1}.sql`、`1_ticket_cloud_create_database.sql` |
| 客户端契约 | `ticket-api/ticket-{program,order,pay}-client/src/main/java/com/ticket/**` |
