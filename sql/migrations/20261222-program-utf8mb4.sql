-- 仅修复曾以 latin1 导入的演出及地区示例文本，不覆盖已经正常或由运营编辑过的值。
-- 执行后刷新节目搜索索引，并使对应的详情、票档和地区缓存失效。
SET NAMES utf8mb4;
USE ticket_program;
CREATE TEMPORARY TABLE seed_text_repair (
    id BIGINT PRIMARY KEY,
    name TEXT, subtitle TEXT, city_name TEXT, venue_name TEXT, description TEXT
) CHARACTER SET utf8mb4;

START TRANSACTION;

INSERT INTO seed_text_repair (id, name) VALUES
    (1, '北京市'),
    (2, '上海市'),
    (3, '广州市'),
    (4, '深圳市'),
    (5, '杭州市'),
    (6, '成都市'),
    (7, '武汉市'),
    (8, '南京市'),
    (9, '西安市'),
    (10, '重庆市');

UPDATE ticket_user.d_area AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.name = s.name
WHERE BINARY t.name = BINARY CONVERT(CONVERT(CAST(s.name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_area.name' AS field, ROW_COUNT() AS repaired;

DELETE FROM seed_text_repair;

INSERT INTO seed_text_repair (id, name) VALUES
    (1, '演唱会'),
    (2, '话剧歌剧'),
    (3, '儿童亲子'),
    (4, '体育比赛');

UPDATE ticket_program.d_program_category AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.name = s.name
WHERE BINARY t.name = BINARY CONVERT(CONVERT(CAST(s.name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program_category.name' AS field, ROW_COUNT() AS repaired;

DELETE FROM seed_text_repair;

INSERT INTO seed_text_repair (id, name) VALUES
    (1, '演唱会'),
    (2, '话剧'),
    (3, '亲子');

UPDATE ticket_program.d_program_group AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.name = s.name
WHERE BINARY t.name = BINARY CONVERT(CONVERT(CAST(s.name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program_group.name' AS field, ROW_COUNT() AS repaired;

DELETE FROM seed_text_repair;

INSERT INTO seed_text_repair (id, name) VALUES
    (2001, '看台票 680'),
    (2002, '内场票 1280'),
    (2003, 'VIP 票 2000'),
    (2004, '普通票 280'),
    (2005, '前排票 480'),
    (2006, '亲子票 180'),
    (2007, '贵宾亲子票 380'),
    (2011, '看台票 680'),
    (2012, '普通票 280'),
    (2013, '亲子票 180');

UPDATE ticket_program.d_ticket_category AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.name = s.name
WHERE BINARY t.name = BINARY CONVERT(CONVERT(CAST(s.name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_ticket_category.name' AS field, ROW_COUNT() AS repaired;

DELETE FROM seed_text_repair;

INSERT INTO seed_text_repair (id, name, subtitle, city_name, venue_name, description) VALUES
    (1001, '周杰伦嘉年华世界巡回演唱会', '北京站', '北京市', '国家体育场（鸟巢）', '华语乐坛天王周杰伦嘉年华世界巡回演唱会北京站，经典曲目全新舞美。'),
    (1002, '老舍经典话剧《茶馆》', '北京人艺演出季', '北京市', '首都剧场', '北京人民艺术剧院经典保留剧目，老舍先生同名话剧。'),
    (1003, '亲子音乐剧《小王子》', '周末亲子专场', '上海市', '上海文化广场', '改编自圣埃克苏佩里同名童话，适合 3-12 岁儿童观看。');

UPDATE ticket_program.d_program AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.title = s.name
WHERE BINARY t.title = BINARY CONVERT(CONVERT(CAST(s.name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program.title' AS field, ROW_COUNT() AS repaired;

UPDATE ticket_program.d_program AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.subtitle = s.subtitle
WHERE BINARY t.subtitle = BINARY CONVERT(CONVERT(CAST(s.subtitle AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program.subtitle' AS field, ROW_COUNT() AS repaired;

UPDATE ticket_program.d_program AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.city_name = s.city_name
WHERE BINARY t.city_name = BINARY CONVERT(CONVERT(CAST(s.city_name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program.city_name' AS field, ROW_COUNT() AS repaired;

UPDATE ticket_program.d_program AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.venue_name = s.venue_name
WHERE BINARY t.venue_name = BINARY CONVERT(CONVERT(CAST(s.venue_name AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program.venue_name' AS field, ROW_COUNT() AS repaired;

UPDATE ticket_program.d_program AS t JOIN seed_text_repair AS s ON t.id = s.id
SET t.description = s.description
WHERE BINARY t.description = BINARY CONVERT(CONVERT(CAST(s.description AS BINARY) USING latin1) USING utf8mb4);
SELECT 'd_program.description' AS field, ROW_COUNT() AS repaired;

COMMIT;
DROP TEMPORARY TABLE seed_text_repair;
