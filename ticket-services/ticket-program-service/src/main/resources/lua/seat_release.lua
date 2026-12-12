-- 取消/退款：锁定或已售 Hash → 未售 Hash，并回补余票
-- KEYS[1] 未售 Hash  KEYS[2] 锁定 Hash  KEYS[3] 已售 Hash  KEYS[4] 余票 Hash
-- ARGV[1] orderNumber  ARGV[2] categoryId  ARGV[3] 座位号 CSV
-- 返回回补后的余票；-1 表示余票 hash/field 不存在（靠数据库对账兜底）
local unsold = KEYS[1]
local locked = KEYS[2]
local sold = KEYS[3]
local stock = KEYS[4]
local order_number = ARGV[1]
local category_id = ARGV[2]
local seat_csv = ARGV[3]

local freed = 0
for seat in string.gmatch(seat_csv, '([^,]+)') do
    local moved = false
    local value = redis.call('HGET', locked, seat)
    if value then
        local owner, info = string.match(value, '^(.-)|(.*)$')
        if owner == order_number then
            redis.call('HDEL', locked, seat)
            redis.call('HSET', unsold, seat, info)
            moved = true
        end
    end
    if not moved then
        local sold_value = redis.call('HGET', sold, seat)
        if sold_value then
            local sold_owner, sold_info = string.match(sold_value, '^(.-)|(.*)$')
            if sold_owner == order_number then
                redis.call('HDEL', sold, seat)
                redis.call('HSET', unsold, seat, sold_info)
                moved = true
            end
        end
    end
    if moved then
        freed = freed + 1
    end
end

if freed > 0 then
    local remain_str = redis.call('HGET', stock, category_id)
    if remain_str then
        return redis.call('HINCRBY', stock, category_id, freed)
    end
end
return -1
