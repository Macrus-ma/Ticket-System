-- 选座扣减：校验余票与座位可用性 → 扣余票 → 未售 Hash 移到锁定 Hash
-- KEYS[1] 未售 Hash  KEYS[2] 锁定 Hash  KEYS[3] 已售 Hash  KEYS[4] 余票 Hash
-- ARGV[1] orderNumber  ARGV[2] categoryId  ARGV[3] quantity
-- ARGV[4] 模式（SPECIFIC/AUTO） ARGV[5] 座位号 CSV（AUTO 时忽略）
-- 返回 { code, remainAfter, 实际锁定的座位号 CSV }
-- code: 0 成功 / -1 余票不足 / -2 座位不可用 / -4 余票 hash 不存在
local unsold = KEYS[1]
local locked = KEYS[2]
local sold = KEYS[3]
local stock = KEYS[4]

local order_number = ARGV[1]
local category_id = ARGV[2]
local quantity = tonumber(ARGV[3])
local mode = ARGV[4]
local seat_csv = ARGV[5]

local remain_str = redis.call('HGET', stock, category_id)
if not remain_str then
    return { -4, 0, '' }
end
local remain = tonumber(remain_str)
if remain < quantity then
    return { -1, remain, '' }
end

local seats = {}
if mode == 'SPECIFIC' then
    local seen = {}
    for seat in string.gmatch(seat_csv, '([^,]+)') do
        if seen[seat] then
            return { -2, remain, '' }
        end
        seen[seat] = true
        if redis.call('HEXISTS', unsold, seat) == 0 then
            return { -2, remain, '' }
        end
        if redis.call('HEXISTS', locked, seat) == 1 or redis.call('HEXISTS', sold, seat) == 1 then
            return { -2, remain, '' }
        end
        seats[#seats + 1] = seat
    end
    if #seats ~= quantity then
        return { -2, remain, '' }
    end
else
    -- 自动配座：优先同排连续座位，否则按座位号顺序取前 N 个
    local all = redis.call('HGETALL', unsold)
    local fields = {}
    for i = 1, #all, 2 do
        fields[#fields + 1] = all[i]
    end
    table.sort(fields)

    local chosen = {}
    if quantity > 1 and #fields >= quantity then
        for i = 1, #fields - quantity + 1 do
            local ok = true
            local base_row, base_col
            for j = 0, quantity - 1 do
                local row, col = string.match(fields[i + j], '^%d+%-(%d+)%-(%d+)$')
                if not row then
                    ok = false
                    break
                end
                row, col = tonumber(row), tonumber(col)
                if j == 0 then
                    base_row, base_col = row, col
                elseif row ~= base_row or col ~= base_col + j then
                    ok = false
                    break
                end
            end
            if ok then
                for j = 0, quantity - 1 do
                    chosen[#chosen + 1] = fields[i + j]
                end
                break
            end
        end
    end
    if #chosen == 0 then
        for i = 1, math.min(quantity, #fields) do
            chosen[#chosen + 1] = fields[i]
        end
    end
    if #chosen < quantity then
        return { -2, remain, '' }
    end
    seats = chosen
end

local new_remain = redis.call('HINCRBY', stock, category_id, -quantity)
local out = {}
for _, seat in ipairs(seats) do
    local info = redis.call('HGET', unsold, seat)
    redis.call('HDEL', unsold, seat)
    redis.call('HSET', locked, seat, order_number .. '|' .. info)
    out[#out + 1] = seat
end
return { 0, new_remain, table.concat(out, ',') }
