-- ============================================================================
-- Ticket-System 交易一致性断言（故障注入恢复后执行）
--
-- 用法（推荐）：
--   .\tools\chaos\run-chaos.ps1 -Auto
--   run-chaos.ps1 会自动检测「分片模式 / 单库模式」，抽取本文件对应的 CORE 段，
--   用 mysql.exe 批处理执行并解析每条断言；发件箱相关表不存在时只跳过 A5。
--
-- 手工执行（只复制其中一个段，两个 LAYOUT 段互斥）：
--   & "C:\Program Files\MySQL\MySQL Server 8.0\bin\mysql.exe" -h127.0.0.1 -P3306 ^
--       -uticket -p --database=ticket_program -N -B < 抽出的段.sql
--   注意：临时表需要默认库，务必带 --database（ticket_program 不参与分片，一定有）。
--
-- 布局约定（与 docker/docker-compose.yml、sql/04_ticket_order.sql、sql/05_ticket_pay.sql 对齐）：
--   分片模式（服务默认）：
--     订单  ticket_order_0.d_order_0..3、ticket_order_1.d_order_0..3
--     发件箱 ticket_order_0/1.d_order_event_0..3（V4 Outbox，老库可能没有）
--     支付  ticket_pay_0/1.d_pay_bill_0..1、d_refund_bill_0..1
--     库存/票档/流水都在单库 ticket_program（不参与分片）
--   单库模式（--spring.profiles.active=single-db）：
--     订单 ticket_order.d_order / d_order_event，支付 ticket_pay.d_pay_bill / d_refund_bill
--
-- 判定协议（run-chaos.ps1 按此解析）：
--   每条断言先输出一行标记  @@ASSERT:<ID>，随后是违规明细行；
--   **违规明细 0 行 = 该断言通过（PASS）**，有行 = 失败（FAIL），脚本打印前几行现场。
--
-- 断言清单：
--   A1  超卖：d_stock_log 累计扣减量 > 票档总库存（题设口径，命中先人工复核）
--   A1B 超卖（严格口径）：累计扣减 - 累计释放 > 票档总库存
--   A1C 票档余量越界：d_ticket_category.remain_stock < 0 或 > total_stock
--   A2  已支付订单缺 PAID 支付单（订单 status=3，但没有 status=3 的支付单）
--   A2B PAID 支付单对应的订单不存在，或订单既不是已支付(3)也不是已退款(4)
--   A3  有扣减流水但订单不存在，且没有释放流水（丢单 / 库存泄漏）
--   A4  已取消(2) / 已退款(4) 订单缺释放流水（库存未回补）
--   A5  发件箱事件已判死(status=3) 但扣减流水未释放（死信补偿没落地）
--
-- 误报窗口（为什么查询里带时间缓冲）：
--   下单链路是「先扣库存 → 发件箱/Kafka 异步落单」，落单最坏由发件箱在
--   dead-after-seconds(默认 180s) 后判死并释放。A3/A5 用 10 分钟缓冲，
--   避免把仍在途的异步落单误判成丢单；A2/A2B 用 60 秒缓冲覆盖「支付单已 PAID
--   但订单服务回调还在重试」的短暂窗口；A4 用 5 分钟覆盖退款/取消的补偿重试。
-- ============================================================================


-- ================= LAYOUT:SHARDED-CORE BEGIN =================
-- 适用：order-service / pay-service 以默认分片模式启动（ticket.sharding.enabled=true）

-- 0. 把 8 个订单分片、4 个支付分片聚合成临时表，后续断言只面对“逻辑表”。
--    临时表只给本次 mysql 会话使用，不落库、不改数据。
DROP TEMPORARY TABLE IF EXISTS tmp_lt_orders;
CREATE TEMPORARY TABLE tmp_lt_orders (
  order_number VARCHAR(64) NOT NULL,
  program_id   BIGINT      NOT NULL,
  status       TINYINT     NOT NULL,
  pay_time     DATETIME    NULL,
  cancel_time  DATETIME    NULL,
  create_time  DATETIME    NULL,
  update_time  DATETIME    NULL,
  KEY idx_order_number (order_number),
  KEY idx_status (status)
) ENGINE = InnoDB;

INSERT INTO tmp_lt_orders (order_number, program_id, status, pay_time, cancel_time, create_time, update_time)
SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_0.d_order_0 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_0.d_order_1 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_0.d_order_2 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_0.d_order_3 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_1.d_order_0 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_1.d_order_1 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_1.d_order_2 WHERE deleted = 0
UNION ALL SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order_1.d_order_3 WHERE deleted = 0;

DROP TEMPORARY TABLE IF EXISTS tmp_lt_pay_bills;
CREATE TEMPORARY TABLE tmp_lt_pay_bills (
  out_order_no VARCHAR(64) NOT NULL,
  order_number VARCHAR(64) NOT NULL,
  status       TINYINT     NOT NULL,
  pay_time     DATETIME    NULL,
  create_time  DATETIME    NULL,
  KEY idx_order_number (order_number),
  KEY idx_status (status)
) ENGINE = InnoDB;

INSERT INTO tmp_lt_pay_bills (out_order_no, order_number, status, pay_time, create_time)
SELECT out_order_no, order_number, status, pay_time, create_time
FROM ticket_pay_0.d_pay_bill_0 WHERE deleted = 0
UNION ALL SELECT out_order_no, order_number, status, pay_time, create_time
FROM ticket_pay_0.d_pay_bill_1 WHERE deleted = 0
UNION ALL SELECT out_order_no, order_number, status, pay_time, create_time
FROM ticket_pay_1.d_pay_bill_0 WHERE deleted = 0
UNION ALL SELECT out_order_no, order_number, status, pay_time, create_time
FROM ticket_pay_1.d_pay_bill_1 WHERE deleted = 0;

-- A1 超卖（题设口径）：累计扣减量 > 票档总库存。预期 0 行。
-- 说明：退票释放后再次售出会让“累计扣减”合法地超过 total_stock，因此 A1 命中
-- 先视为“需要人工复核”，A1B（净扣减）才是无歧义的超卖。
SELECT '@@ASSERT:A1' AS assertion;
SELECT l.program_id,
       l.category_id,
       SUM(l.quantity) AS deduct_total,
       c.total_stock
FROM ticket_program.d_stock_log l
JOIN ticket_program.d_ticket_category c ON c.id = l.category_id
WHERE l.type = 1
  AND l.deleted = 0
GROUP BY l.program_id, l.category_id, c.total_stock
HAVING SUM(l.quantity) > c.total_stock;

-- A1B 超卖（严格口径）：净扣减（扣减-释放）> 票档总库存。预期 0 行。
SELECT '@@ASSERT:A1B' AS assertion;
SELECT s.program_id,
       s.category_id,
       s.deduct_total,
       s.release_total,
       s.deduct_total - s.release_total AS net_sold,
       c.total_stock
FROM (
    SELECT program_id,
           category_id,
           SUM(CASE WHEN type = 1 THEN quantity ELSE 0 END) AS deduct_total,
           SUM(CASE WHEN type = 2 THEN quantity ELSE 0 END) AS release_total
    FROM ticket_program.d_stock_log
    WHERE deleted = 0
    GROUP BY program_id, category_id
) s
JOIN ticket_program.d_ticket_category c ON c.id = s.category_id
WHERE s.deduct_total - s.release_total > c.total_stock;

-- A1C 票档余量越界：DB remain_stock 为负或超过总库存。预期 0 行。
-- DB 余量是 Redis 的对账基准，越界说明扣减/回补链路有 bug 或被手工改坏。
SELECT '@@ASSERT:A1C' AS assertion;
SELECT c.program_id, c.id AS category_id, c.name, c.total_stock, c.remain_stock
FROM ticket_program.d_ticket_category c
WHERE c.deleted = 0
  AND (c.remain_stock < 0 OR c.remain_stock > c.total_stock);

-- A2 已支付订单缺 PAID 支付单。预期 0 行。
-- 用 60s 缓冲排除「支付单刚 PAID、订单回调还在重试」的正常在途态。
SELECT '@@ASSERT:A2' AS assertion;
SELECT o.order_number, o.program_id, o.pay_time
FROM tmp_lt_orders o
LEFT JOIN tmp_lt_pay_bills p
       ON p.order_number = o.order_number AND p.status = 3
WHERE o.status = 3
  AND o.pay_time IS NOT NULL
  AND o.pay_time < (NOW() - INTERVAL 60 SECOND)
  AND p.out_order_no IS NULL;

-- A2B PAID 支付单但订单缺失/状态异常。预期 0 行。
-- 订单 3=已支付、4=已退款；退款流程会把支付单同步为 4，所以这里只报“订单没进 3/4”的异常。
SELECT '@@ASSERT:A2B' AS assertion;
SELECT p.order_number, p.out_order_no, p.pay_time, o.status AS order_status
FROM tmp_lt_pay_bills p
LEFT JOIN tmp_lt_orders o ON o.order_number = p.order_number
WHERE p.status = 3
  AND p.pay_time IS NOT NULL
  AND p.pay_time < (NOW() - INTERVAL 60 SECOND)
  AND (o.order_number IS NULL OR o.status NOT IN (3, 4));

-- A3 有扣减流水但订单不存在（丢单），且没有释放流水（库存没被补偿）。预期 0 行。
-- 10 分钟缓冲覆盖发件箱 dead-after-seconds(默认180s) 的最坏判死时间；
-- 如果同一订单已有 type=2 释放流水，说明“扣了又退”是补偿动作，不算丢单。
SELECT '@@ASSERT:A3' AS assertion;
SELECT l.order_number, l.program_id, l.category_id, l.quantity, l.create_time
FROM ticket_program.d_stock_log l
LEFT JOIN tmp_lt_orders o ON o.order_number = l.order_number
WHERE l.type = 1
  AND l.deleted = 0
  AND o.order_number IS NULL
  AND l.create_time < (NOW() - INTERVAL 10 MINUTE)
  AND NOT EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log r
      WHERE r.order_number = l.order_number
        AND r.type = 2
        AND r.deleted = 0
  );

-- A4 已取消(2) / 已退款(4) 订单缺释放流水。预期 0 行。
-- 5 分钟缓冲覆盖取消/退款后的补偿重试；CAS 状态已变更但库存回补失败会被这里抓到。
SELECT '@@ASSERT:A4' AS assertion;
SELECT o.order_number, o.status, o.cancel_time, o.update_time
FROM tmp_lt_orders o
WHERE o.status IN (2, 4)
  AND o.update_time < (NOW() - INTERVAL 5 MINUTE)
  AND NOT EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log r
      WHERE r.order_number = o.order_number
        AND r.type = 2
        AND r.deleted = 0
  );

-- ================= LAYOUT:SHARDED-CORE END =================


-- ================= LAYOUT:SHARDED-OUTBOX BEGIN =================
-- A5 依赖 V4 发件箱表 d_order_event；老库/未初始化该表时由 run-chaos 跳过。

DROP TEMPORARY TABLE IF EXISTS tmp_lt_outbox;
CREATE TEMPORARY TABLE tmp_lt_outbox (
  order_number VARCHAR(64) NOT NULL,
  status       TINYINT     NOT NULL,
  retry_count  INT         NOT NULL,
  update_time  DATETIME    NULL,
  KEY idx_order_number (order_number),
  KEY idx_status (status)
) ENGINE = InnoDB;

INSERT INTO tmp_lt_outbox (order_number, status, retry_count, update_time)
SELECT order_number, status, retry_count, update_time
FROM ticket_order_0.d_order_event_0 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_0.d_order_event_1 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_0.d_order_event_2 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_0.d_order_event_3 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_1.d_order_event_0 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_1.d_order_event_1 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_1.d_order_event_2 WHERE deleted = 0
UNION ALL SELECT order_number, status, retry_count, update_time
FROM ticket_order_1.d_order_event_3 WHERE deleted = 0;

-- A5 发件箱已判死(3) 但扣减流水未释放。预期 0 行。
-- 判死事件说明异步落单彻底失败，OrderOutboxService 必须同时释放库存；
-- 若这里命中，说明「死信补偿」没落地，对应库存会永久占用。
SELECT '@@ASSERT:A5' AS assertion;
SELECT e.order_number, e.retry_count, e.update_time
FROM tmp_lt_outbox e
WHERE e.status = 3
  AND e.update_time < (NOW() - INTERVAL 10 MINUTE)
  AND EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log d
      WHERE d.order_number = e.order_number
        AND d.type = 1
        AND d.deleted = 0
  )
  AND NOT EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log r
      WHERE r.order_number = e.order_number
        AND r.type = 2
        AND r.deleted = 0
  );

-- ================= LAYOUT:SHARDED-OUTBOX END =================


-- ================= LAYOUT:SINGLE-CORE BEGIN =================
-- 适用：--spring.profiles.active=single-db 启动的 order/pay 服务（单库 ticket_order / ticket_pay）

DROP TEMPORARY TABLE IF EXISTS tmp_lt_orders;
CREATE TEMPORARY TABLE tmp_lt_orders (
  order_number VARCHAR(64) NOT NULL,
  program_id   BIGINT      NOT NULL,
  status       TINYINT     NOT NULL,
  pay_time     DATETIME    NULL,
  cancel_time  DATETIME    NULL,
  create_time  DATETIME    NULL,
  update_time  DATETIME    NULL,
  KEY idx_order_number (order_number),
  KEY idx_status (status)
) ENGINE = InnoDB;

INSERT INTO tmp_lt_orders (order_number, program_id, status, pay_time, cancel_time, create_time, update_time)
SELECT order_number, program_id, status, pay_time, cancel_time, create_time, update_time
FROM ticket_order.d_order WHERE deleted = 0;

DROP TEMPORARY TABLE IF EXISTS tmp_lt_pay_bills;
CREATE TEMPORARY TABLE tmp_lt_pay_bills (
  out_order_no VARCHAR(64) NOT NULL,
  order_number VARCHAR(64) NOT NULL,
  status       TINYINT     NOT NULL,
  pay_time     DATETIME    NULL,
  create_time  DATETIME    NULL,
  KEY idx_order_number (order_number),
  KEY idx_status (status)
) ENGINE = InnoDB;

INSERT INTO tmp_lt_pay_bills (out_order_no, order_number, status, pay_time, create_time)
SELECT out_order_no, order_number, status, pay_time, create_time
FROM ticket_pay.d_pay_bill WHERE deleted = 0;

-- 以下 7 条断言与分片 CORE 段完全相同，只更换了数据来源。预期均为 0 行。
SELECT '@@ASSERT:A1' AS assertion;
SELECT l.program_id,
       l.category_id,
       SUM(l.quantity) AS deduct_total,
       c.total_stock
FROM ticket_program.d_stock_log l
JOIN ticket_program.d_ticket_category c ON c.id = l.category_id
WHERE l.type = 1
  AND l.deleted = 0
GROUP BY l.program_id, l.category_id, c.total_stock
HAVING SUM(l.quantity) > c.total_stock;

SELECT '@@ASSERT:A1B' AS assertion;
SELECT s.program_id,
       s.category_id,
       s.deduct_total,
       s.release_total,
       s.deduct_total - s.release_total AS net_sold,
       c.total_stock
FROM (
    SELECT program_id,
           category_id,
           SUM(CASE WHEN type = 1 THEN quantity ELSE 0 END) AS deduct_total,
           SUM(CASE WHEN type = 2 THEN quantity ELSE 0 END) AS release_total
    FROM ticket_program.d_stock_log
    WHERE deleted = 0
    GROUP BY program_id, category_id
) s
JOIN ticket_program.d_ticket_category c ON c.id = s.category_id
WHERE s.deduct_total - s.release_total > c.total_stock;

SELECT '@@ASSERT:A1C' AS assertion;
SELECT c.program_id, c.id AS category_id, c.name, c.total_stock, c.remain_stock
FROM ticket_program.d_ticket_category c
WHERE c.deleted = 0
  AND (c.remain_stock < 0 OR c.remain_stock > c.total_stock);

SELECT '@@ASSERT:A2' AS assertion;
SELECT o.order_number, o.program_id, o.pay_time
FROM tmp_lt_orders o
LEFT JOIN tmp_lt_pay_bills p
       ON p.order_number = o.order_number AND p.status = 3
WHERE o.status = 3
  AND o.pay_time IS NOT NULL
  AND o.pay_time < (NOW() - INTERVAL 60 SECOND)
  AND p.out_order_no IS NULL;

SELECT '@@ASSERT:A2B' AS assertion;
SELECT p.order_number, p.out_order_no, p.pay_time, o.status AS order_status
FROM tmp_lt_pay_bills p
LEFT JOIN tmp_lt_orders o ON o.order_number = p.order_number
WHERE p.status = 3
  AND p.pay_time IS NOT NULL
  AND p.pay_time < (NOW() - INTERVAL 60 SECOND)
  AND (o.order_number IS NULL OR o.status NOT IN (3, 4));

SELECT '@@ASSERT:A3' AS assertion;
SELECT l.order_number, l.program_id, l.category_id, l.quantity, l.create_time
FROM ticket_program.d_stock_log l
LEFT JOIN tmp_lt_orders o ON o.order_number = l.order_number
WHERE l.type = 1
  AND l.deleted = 0
  AND o.order_number IS NULL
  AND l.create_time < (NOW() - INTERVAL 10 MINUTE)
  AND NOT EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log r
      WHERE r.order_number = l.order_number
        AND r.type = 2
        AND r.deleted = 0
  );

SELECT '@@ASSERT:A4' AS assertion;
SELECT o.order_number, o.status, o.cancel_time, o.update_time
FROM tmp_lt_orders o
WHERE o.status IN (2, 4)
  AND o.update_time < (NOW() - INTERVAL 5 MINUTE)
  AND NOT EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log r
      WHERE r.order_number = o.order_number
        AND r.type = 2
        AND r.deleted = 0
  );

-- ================= LAYOUT:SINGLE-CORE END =================


-- ================= LAYOUT:SINGLE-OUTBOX BEGIN =================
DROP TEMPORARY TABLE IF EXISTS tmp_lt_outbox;
CREATE TEMPORARY TABLE tmp_lt_outbox (
  order_number VARCHAR(64) NOT NULL,
  status       TINYINT     NOT NULL,
  retry_count  INT         NOT NULL,
  update_time  DATETIME    NULL,
  KEY idx_order_number (order_number),
  KEY idx_status (status)
) ENGINE = InnoDB;

INSERT INTO tmp_lt_outbox (order_number, status, retry_count, update_time)
SELECT order_number, status, retry_count, update_time
FROM ticket_order.d_order_event WHERE deleted = 0;

SELECT '@@ASSERT:A5' AS assertion;
SELECT e.order_number, e.retry_count, e.update_time
FROM tmp_lt_outbox e
WHERE e.status = 3
  AND e.update_time < (NOW() - INTERVAL 10 MINUTE)
  AND EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log d
      WHERE d.order_number = e.order_number
        AND d.type = 1
        AND d.deleted = 0
  )
  AND NOT EXISTS (
      SELECT 1
      FROM ticket_program.d_stock_log r
      WHERE r.order_number = e.order_number
        AND r.type = 2
        AND r.deleted = 0
  );

-- ================= LAYOUT:SINGLE-OUTBOX END =================
