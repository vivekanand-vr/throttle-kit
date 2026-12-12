-- Token bucket with lazy refill. See docs/PRODUCT.md §9.5.
-- KEYS[1] = rl:{<ruleId>:<identity>}:tb
-- ARGV[1] = capacity, ARGV[2] = refill_per_sec, ARGV[3] = cost, ARGV[4] = now_ms (0 = use Redis TIME)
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

local data   = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local ts     = tonumber(data[2])
if tokens == nil then
  tokens, ts = capacity, now
end

-- Time never goes backwards for a key (failover to a replica with a slower clock, an NTP step). Without
-- this, the older time was stored as ts and the same interval was refilled twice.
if now < ts then now = ts end

local elapsed = now - ts
tokens = math.min(capacity, tokens + (elapsed / 1000.0) * rate)

local allowed, retry_ms = 0, 0
if tokens + EPS >= cost then
  tokens = math.max(0, tokens - cost)
  allowed = 1
else
  retry_ms = math.ceil(((cost - tokens) / rate) * 1000)
end

local reset_ms = math.ceil(((capacity - tokens) / rate) * 1000)
redis.call('HSET', KEYS[1], 'tokens', tokens, 'ts', now)
redis.call('PEXPIRE', KEYS[1], math.ceil((capacity / rate) * 1000) * 2)
return { allowed, math.floor(tokens), retry_ms, reset_ms, now }
