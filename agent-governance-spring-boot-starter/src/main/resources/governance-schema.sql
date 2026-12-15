-- 治理层建表脚本（PostgreSQL）。生产环境请按行内 DBA 规范补充分区、保留策略和权限。

-- 1) 用户-角色（User 层）
CREATE TABLE IF NOT EXISTS acl_user_role (
    tenant_id VARCHAR(64)  NOT NULL,
    user_id   VARCHAR(64)  NOT NULL,
    role      VARCHAR(64)  NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, user_id, role)
);
CREATE INDEX IF NOT EXISTS idx_acl_user_role_user ON acl_user_role (tenant_id, user_id);

-- 2) Agent 级策略（Agent 层）
CREATE TABLE IF NOT EXISTS acl_agent_policy (
    tenant_id VARCHAR(64) NOT NULL,
    agent_id  VARCHAR(64) NOT NULL,
    mode      VARCHAR(16) NOT NULL CHECK (mode IN ('NONE','FILTER','REJECT')),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, agent_id)
);

-- 3) Skill 级策略（Skill 层）
CREATE TABLE IF NOT EXISTS acl_skill_policy (
    tenant_id VARCHAR(64) NOT NULL,
    agent_id  VARCHAR(64) NOT NULL,
    skill_id  VARCHAR(128) NOT NULL,
    mode      VARCHAR(16) NOT NULL CHECK (mode IN ('NONE','FILTER','REJECT')),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, agent_id, skill_id)
);

-- 4) 审计日志：保存期限不低于业务存续期，生产建议按月分区 + 冷归档
CREATE TABLE IF NOT EXISTS agent_audit_log (
    id           BIGSERIAL PRIMARY KEY,
    trace_id     VARCHAR(64),
    tenant_id    VARCHAR(64),
    user_id      VARCHAR(64),
    channel      VARCHAR(32),
    session_id   VARCHAR(128),
    scenario     VARCHAR(128),
    action       VARCHAR(64),
    intent_id    VARCHAR(64),
    decision_path TEXT,
    skill_id     VARCHAR(128),
    tool_name    VARCHAR(128),
    args_digest  VARCHAR(160),
    result_digest VARCHAR(160),
    risk         VARCHAR(16),
    latency_ms   BIGINT,
    tokens       INTEGER,
    model        VARCHAR(64),
    decision     VARCHAR(32),
    created_at   TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_audit_trace ON agent_audit_log (trace_id);
CREATE INDEX IF NOT EXISTS idx_audit_tenant_time ON agent_audit_log (tenant_id, created_at);
CREATE INDEX IF NOT EXISTS idx_audit_action ON agent_audit_log (action, created_at);

-- 5) 评测样本
CREATE TABLE IF NOT EXISTS agent_eval_sample (
    id               BIGSERIAL PRIMARY KEY,
    scenario         VARCHAR(128),
    tenant_id        VARCHAR(64),
    query            TEXT,
    intent_id        VARCHAR(64),
    expected_skill   VARCHAR(128),
    actual_skill     VARCHAR(128),
    success          BOOLEAN,
    compliance_reject BOOLEAN,
    risk             VARCHAR(16),
    latency_ms       BIGINT,
    cost             NUMERIC(12,4),
    created_at       TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_eval_scenario_time ON agent_eval_sample (scenario, created_at);

-- 6) 评测集：按 name + version 唯一，payload 保存完整用例 JSON
CREATE TABLE IF NOT EXISTS agent_eval_set (
    name        VARCHAR(128) NOT NULL,
    version     VARCHAR(64)  NOT NULL,
    scenario    VARCHAR(128),
    description VARCHAR(512),
    payload     TEXT NOT NULL,
    created_at  TIMESTAMP NOT NULL,
    PRIMARY KEY (name, version)
);

-- 7) 评测报告：payload 保存四维度明细，可用 traceId 回放审计链
CREATE TABLE IF NOT EXISTS agent_eval_report (
    id          VARCHAR(64) PRIMARY KEY,
    set_name    VARCHAR(128),
    set_version VARCHAR(64),
    version     VARCHAR(64),
    judger      VARCHAR(32),
    scenario    VARCHAR(128),
    metrics_json TEXT,
    payload     TEXT NOT NULL,
    created_at  TIMESTAMP NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_eval_report_version ON agent_eval_report (set_name, version, created_at);

-- 8) 门禁判定结果：保留每次基线/候选对比，支撑发布审计
CREATE TABLE IF NOT EXISTS agent_eval_gate_decision (
    id           BIGSERIAL PRIMARY KEY,
    baseline_id  VARCHAR(64),
    candidate_id VARCHAR(64),
    passed       BOOLEAN NOT NULL,
    payload      TEXT NOT NULL,
    created_at   TIMESTAMP NOT NULL
);
