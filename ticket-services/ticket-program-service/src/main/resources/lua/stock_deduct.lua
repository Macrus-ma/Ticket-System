-- 库存扣减脚本：单次原子完成“校验余量 + 扣减”，避免先 HGET 再 HINCRBY 的并发超卖窗口。
-- KEYS[1] = ticket:stock:{programId}
-- ARGV[1] = categoryId
-- ARGV[2] = quantity
-- 返回：>=0 扣减后的余量；-1 余票不足；-2 票档字段不存在（余票 hash 未初始化或已过期）
local stockKey = KEYS[1]
local categoryId = ARGV[1]
local quantity = tonumber(ARGV[2])

if quantity == nil or quantity <= 0 then
    return -1
end

local remain = redis.call('HGET', stockKey, categoryId)
if not remain then
    return -2
end

remain = tonumber(remain)
if remain < quantity then
    return -1
end

return redis.call('HINCRBY', stockKey, categoryId, -quantity)
