-- Leaky bucket, meter variant. See docs/PRODUCT.md §9.6.
-- KEYS[1] = rl:{<ruleId>:<identity>}:lb
-- ARGV[1] = capacity, ARGV[2] = leak_per_sec, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
-- Returns { allowed (0|1), remaining, retry_after_ms, reset_after_ms, now_ms }
local capacity = tonumber(ARGV[1])
local rate     = tonumber(ARGV[2])
local cost     = tonumber(ARGV[3])
local now      = tonumber(ARGV[4])
if now == 0 then
  local t = redis.call('TIME')
  now = tonumber(t[1]) * 1000 + math.floor(tonumber(t[2]) / 1000)
end

-- Float tolerance: sums like 0.1 + 0.2 must not reject a request that exactly fits.
local EPS = 0.000001

local data  = redis.call('HMGET', KEYS[1], 'level', 'ts')
local level = tonumber(data[1]) or 0
local ts    = tonumber(data[2]) or now

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step). Without
-- this, the level rose and the same interval later drained twice.
if now < ts then now = ts end

level = math.max(0, level - ((now - ts) / 1000.0) * rate)

local allowed, retry_ms = 0, 0
if level + cost <= capacity + EPS then
  level = math.min(capacity, level + cost)
  allowed = 1
else
  retry_ms = math.ceil(((level + cost - capacity) / rate) * 1000)
end

local reset_ms = math.ceil((level / rate) * 1000)
redis.call('HSET', KEYS[1], 'level', level, 'ts', now)
redis.call('PEXPIRE', KEYS[1], math.ceil((capacity / rate) * 1000) * 2)
return { allowed, math.floor(capacity - level), retry_ms, reset_ms, now }
