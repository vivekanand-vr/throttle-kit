-- Sliding window counter (recommended default). See docs/PRODUCT.md §9.4.
-- KEYS[1] = rl:{<ruleId>:<identity>}:sw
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

-- Float tolerance: sums like 0.1 + 0.2 must not reject a request that exactly fits.
local EPS = 0.000001

local w    = math.floor(now / window)
local data = redis.call('HMGET', KEYS[1], 'win', 'cur', 'prev')
local win  = tonumber(data[1])
local cur  = tonumber(data[2]) or 0
local prev = tonumber(data[3]) or 0

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step): a window
-- older than the stored one counts as the stored one. Without this the counts of a later window were
-- used with an older window's weight, and the stored window index went backwards.
if win ~= nil and win > w then
  w = win
  now = math.max(now, w * window)
end

if win == nil then            -- first request ever
  cur, prev = 0, 0
elseif w == win + 1 then      -- rolled into the next window
  prev, cur = cur, 0
elseif w > win + 1 then       -- idle for 2+ windows
  prev, cur = 0, 0
end

local into     = now - w * window
local weight   = 1 - (into / window)
local estimate = cur + prev * weight
local reset_ms = window - into

local allowed, retry_ms = 0, 0
if estimate + cost <= limit + EPS then
  cur = cur + cost
  estimate = estimate + cost
  allowed = 1
else
  local room = limit - cur - cost
  if room >= 0 and prev > 0 then
    -- Blocked by the previous window's weight alone: wait until prev * (1 - t/window) <= room.
    local t_needed = (1 - room / prev) * window
    retry_ms = math.max(1, math.ceil(t_needed - into))
  elseif cost <= limit and cur > 0 then
    -- The current window alone is full. In the next window it becomes prev, so the request still has
    -- to wait for it to fade: cur * (1 - t/window) + cost <= limit, with t counted from that window's
    -- start. (Waiting only until the next window starts was a lower bound: a second 429.)
    local t_next = (1 - (limit - cost) / cur) * window
    retry_ms = reset_ms + math.max(0, math.ceil(t_next))
  else
    retry_ms = reset_ms                            -- cost > limit: it can never fit
  end
end

redis.call('HSET', KEYS[1], 'win', w, 'cur', cur, 'prev', prev)
redis.call('PEXPIRE', KEYS[1], window * 2)
return { allowed, math.max(0, math.floor(limit - estimate)), retry_ms, reset_ms, now }
