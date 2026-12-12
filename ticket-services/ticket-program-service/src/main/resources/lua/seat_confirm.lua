-- 支付成功：锁定 Hash → 已售 Hash，只迁移属于该订单的座位（CAS：value 前缀校验）
-- KEYS[1] 锁定 Hash  KEYS[2] 已售 Hash
-- ARGV[1] orderNumber  ARGV[2] 座位号 CSV
-- 返回迁移数量
local locked = KEYS[1]
local sold = KEYS[2]
local order_number = ARGV[1]
local seat_csv = ARGV[2]

local count = 0
for seat in string.gmatch(seat_csv, '([^,]+)') do
    local value = redis.call('HGET', locked, seat)
    if value then
        local owner, info = string.match(value, '^(.-)|(.*)$')
        if owner == order_number then
            redis.call('HDEL', locked, seat)
            redis.call('HSET', sold, seat, value)
            count = count + 1
        end
    end
end
return count
