-- Fixed window (baseline, flawed at window edges on purpose). See docs/PRODUCT.md §9.3.
-- KEYS[1] = rl:{<ruleId>:<identity>}:fw
-- ARGV[1] = limit, ARGV[2] = window_ms, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
-- Returns { allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }
local limit  = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local cost   = tonumber(ARGV[3])
local now    = tonumber(ARGV[4])
if now == 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

local win    = math.floor(now / window)
local data   = redis.call('HMGET', KEYS[1], 'win', 'count')
local stored = tonumber(data[1])

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step): a window
-- older than the stored one counts as the stored one. Without this the count reset to 0, and a full
-- limit was admitted again each time the clock stepped back.
if stored ~= nil and stored > win then
  win = stored
  now = math.max(now, win * window)
end

local count = 0
if stored == win then count = tonumber(data[2]) end

local reset_ms = (win + 1) * window - now
local allowed, retry_ms = 0, 0
if count + cost <= limit then
  count = count + cost
  allowed = 1
else
  retry_ms = reset_ms
end

redis.call('HSET', KEYS[1], 'win', win, 'count', count)
redis.call('PEXPIRE', KEYS[1], window * 2)
return { allowed, limit - count, retry_ms, reset_ms, now }
