-- 在节目、订单、支付写服务停写期间执行一次。
USE ticket_program;

INSERT INTO d_program_show_time (id, program_id, show_time, status)
SELECT seed.last_id + ROW_NUMBER() OVER (ORDER BY p.id), p.id, p.show_time, IF(p.status = 1, 1, 0)
FROM d_program p
CROSS JOIN (SELECT COALESCE(MAX(id), 0) AS last_id FROM d_program_show_time) seed
LEFT JOIN d_program_show_time s ON s.program_id = p.id AND s.show_time = p.show_time
WHERE s.id IS NULL;

ALTER TABLE d_ticket_category ADD COLUMN show_time_id BIGINT NULL;
UPDATE d_ticket_category c
JOIN d_program p ON p.id = c.program_id
JOIN d_program_show_time s ON s.program_id = p.id AND s.show_time = p.show_time
SET c.show_time_id = s.id;
ALTER TABLE d_ticket_category
    MODIFY show_time_id BIGINT NOT NULL,
    DROP INDEX uk_program_name,
    ADD UNIQUE KEY uk_show_category_name (show_time_id, name);

ALTER TABLE d_seat ADD COLUMN show_time_id BIGINT NULL;
UPDATE d_seat s JOIN d_ticket_category c ON c.id = s.category_id SET s.show_time_id = c.show_time_id;
ALTER TABLE d_seat
    MODIFY show_time_id BIGINT NOT NULL,
    DROP INDEX uk_program_seat,
    ADD UNIQUE KEY uk_show_seat (show_time_id, seat_no);

ALTER TABLE d_stock_log
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN show_time DATETIME NULL,
    ADD COLUMN category_name VARCHAR(50) NULL,
    ADD COLUMN unit_price DECIMAL(10,2) NULL,
    ADD KEY idx_type_created (type, create_time, id);

CREATE TABLE IF NOT EXISTS d_stock_reservation (
  order_number VARCHAR(64) NOT NULL,
  released BOOLEAN NOT NULL,
  PRIMARY KEY (order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS d_stock_cache_task (
  category_id BIGINT NOT NULL,
  show_time_id BIGINT NOT NULL,
  revision BIGINT NOT NULL,
  applied_revision BIGINT NOT NULL,
  update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (category_id),
  KEY idx_cache_task_updated (update_time, category_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
