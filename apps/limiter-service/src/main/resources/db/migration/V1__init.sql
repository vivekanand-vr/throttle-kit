-- ThrottleKit control-plane schema. See docs/PRODUCT.md §10.1.

CREATE TABLE rate_rule (
  id              UUID         PRIMARY KEY,
  name            VARCHAR(120) NOT NULL UNIQUE,      -- public ruleId; immutable after creation
  description     TEXT,
  algorithm       VARCHAR(30)  NOT NULL
                  CHECK (algorithm IN ('FIXED_WINDOW','SLIDING_WINDOW','TOKEN_BUCKET','LEAKY_BUCKET')),
  limit_count     INT          NOT NULL CHECK (limit_count > 0),
  window_seconds  INT          NOT NULL CHECK (window_seconds > 0),
  burst           INT          CHECK (burst IS NULL OR burst > 0),
  failure_mode    VARCHAR(12)  NOT NULL DEFAULT 'FAIL_OPEN'
                  CHECK (failure_mode IN ('FAIL_OPEN','FAIL_CLOSED')),
  enabled         BOOLEAN      NOT NULL DEFAULT TRUE,
  version         BIGINT       NOT NULL DEFAULT 1,
  created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
  updated_at      TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE rule_override (
  id              UUID         PRIMARY KEY,
  rule_id         UUID         NOT NULL REFERENCES rate_rule(id) ON DELETE CASCADE,
  match_value     VARCHAR(200) NOT NULL,             -- 'key:<identity>' or 'tier:<tier>'
  limit_count     INT          NOT NULL CHECK (limit_count > 0),
  window_seconds  INT          NOT NULL CHECK (window_seconds > 0),
  burst           INT          CHECK (burst IS NULL OR burst > 0),
  UNIQUE (rule_id, match_value)
);

CREATE TABLE api_credential (
  id              UUID         PRIMARY KEY,
  name            VARCHAR(120) NOT NULL,
  key_prefix      VARCHAR(16)  NOT NULL,             -- shown in UI, e.g. 'tk_live_9f2c'
  key_hash        VARCHAR(128) NOT NULL UNIQUE,      -- SHA-256 hex; raw key is never stored
  scope           VARCHAR(10)  NOT NULL DEFAULT 'CHECK'
                  CHECK (scope IN ('CHECK','ADMIN')),
  created_at      TIMESTAMPTZ  NOT NULL DEFAULT now(),
  last_used_at    TIMESTAMPTZ,
  revoked_at      TIMESTAMPTZ
);

CREATE TABLE rule_audit (
  id              BIGSERIAL    PRIMARY KEY,
  rule_id         UUID,
  actor           VARCHAR(120),
  action          VARCHAR(30)  NOT NULL,             -- CREATED | UPDATED | DELETED | ENABLED | DISABLED
  diff            JSONB,
  at              TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE INDEX idx_rule_audit_rule_at ON rule_audit (rule_id, at DESC);
