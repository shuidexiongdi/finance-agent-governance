-- ============================================================================
-- 阶段三：PostgreSQL schema-per-tenant 物理隔离初始化脚本
-- 用法：psql -U <user> -d <db> -f pg-schema-per-tenant.sql
--
-- 设计：
--   1) public schema 保存公共表结构模板（仅 DDL，不放业务数据）；
--   2) 每个租户一个独立 schema（t_<tenant>），从 public 模板复制全部表结构 + 索引；
--   3) 应用按 AgentContext.tenantId 路由连接池，connectionInitSql 设 search_path 到租户 schema，
--      因此租户之间表物理分离，无法跨租户读写；
--   4) 纵深防御 A —— CHECK 约束：每个租户 schema 的 tenant_id 列被硬绑定到该 schema 的租户，
--      即便有人绕过 search_path 用全限定名跨 schema 写入，也会因 tenant_id 不匹配被拒；
--      NULL 同样拒绝（CHECK 对 NULL 默认放行，故显式加 IS NOT NULL）。
--   5) 纵深防御 B —— RLS 策略：同时校验 tenant_id = app.current_tenant 且
--      app.current_schema = 本 schema（均由 connectionInitSql 设置），双条件缺一不可；
--      FORCE ROW LEVEL SECURITY 让表 owner 也受约束（superuser 除外）。
--   6) 租户↔schema 映射登记在 public.tenant_schema_registry，便于审计与自动化核对。
-- ============================================================================

-- ---------- 1. public 模板表（与 governance-schema.sql 结构一致） ----------
CREATE TABLE IF NOT EXISTS public.acl_user_role (
    tenant_id VARCHAR(64) NOT NULL,
    user_id   VARCHAR(64) NOT NULL,
    role      VARCHAR(64) NOT NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, user_id, role)
);
CREATE TABLE IF NOT EXISTS public.acl_agent_policy (
    tenant_id VARCHAR(64) NOT NULL,
    agent_id  VARCHAR(64) NOT NULL,
    mode      VARCHAR(16) NOT NULL CHECK (mode IN ('NONE','FILTER','REJECT')),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, agent_id)
);
CREATE TABLE IF NOT EXISTS public.acl_skill_policy (
    tenant_id VARCHAR(64) NOT NULL,
    agent_id  VARCHAR(64) NOT NULL,
    skill_id  VARCHAR(128) NOT NULL,
    mode      VARCHAR(16) NOT NULL CHECK (mode IN ('NONE','FILTER','REJECT')),
    updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (tenant_id, agent_id, skill_id)
);
CREATE TABLE IF NOT EXISTS public.agent_audit_log (
    id BIGSERIAL PRIMARY KEY,
    trace_id VARCHAR(64), tenant_id VARCHAR(64), user_id VARCHAR(64), channel VARCHAR(32),
    session_id VARCHAR(128), scenario VARCHAR(128), action VARCHAR(64), intent_id VARCHAR(64),
    decision_path TEXT, skill_id VARCHAR(128), tool_name VARCHAR(128),
    args_digest VARCHAR(160), result_digest VARCHAR(160), risk VARCHAR(16),
    latency_ms BIGINT, tokens INTEGER, model VARCHAR(64), decision VARCHAR(32),
    created_at TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS public.agent_eval_sample (
    id BIGSERIAL PRIMARY KEY,
    scenario VARCHAR(128), tenant_id VARCHAR(64), query TEXT, intent_id VARCHAR(64),
    expected_skill VARCHAR(128), actual_skill VARCHAR(128), success BOOLEAN,
    compliance_reject BOOLEAN, risk VARCHAR(16), latency_ms BIGINT,
    cost NUMERIC(12,4), created_at TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS public.agent_eval_set (
    name VARCHAR(128) NOT NULL, version VARCHAR(64) NOT NULL, scenario VARCHAR(128),
    description VARCHAR(512), payload TEXT NOT NULL, created_at TIMESTAMP NOT NULL,
    PRIMARY KEY (name, version)
);
CREATE TABLE IF NOT EXISTS public.agent_eval_report (
    id VARCHAR(64) PRIMARY KEY, set_name VARCHAR(128), set_version VARCHAR(64),
    version VARCHAR(64), judger VARCHAR(32), scenario VARCHAR(128),
    metrics_json TEXT, payload TEXT NOT NULL, created_at TIMESTAMP NOT NULL
);
CREATE TABLE IF NOT EXISTS public.agent_eval_gate_decision (
    id BIGSERIAL PRIMARY KEY, baseline_id VARCHAR(64), candidate_id VARCHAR(64),
    passed BOOLEAN NOT NULL, payload TEXT NOT NULL, created_at TIMESTAMP NOT NULL
);

-- 租户↔schema 注册表：集中登记映射，便于审计与自动化核对（不参与 RLS）。
CREATE TABLE IF NOT EXISTS public.tenant_schema_registry (
    tenant_id  VARCHAR(64) PRIMARY KEY,
    schema_name VARCHAR(64) NOT NULL UNIQUE
);

-- 阶段四-1：SkillsHub 技能版本资产（平台级资产，集中托管、跨租户共享）。
-- 不按租户物理隔离：灰度名单 gray_tenants 本身就是跨租户的版本生效控制，
-- 发布/回滚由管理端 RBAC 保护（阶段四-4）。不放进 tenant_tables，故不参与 RLS/CHECK。
CREATE TABLE IF NOT EXISTS public.agent_skill_version (
    skill_id       VARCHAR(128) NOT NULL,
    version        VARCHAR(64) NOT NULL,
    spec_json      TEXT NOT NULL,
    status         VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE','GRAY','ARCHIVED')),
    gray_tenants   VARCHAR(1024),
    gate_report_id VARCHAR(64),
    gate_passed    BOOLEAN NOT NULL DEFAULT FALSE,
    published_by   VARCHAR(64),
    created_at     TIMESTAMP NOT NULL,
    PRIMARY KEY (skill_id, version)
);

-- ---------- 2. 按租户创建独立 schema + 复制表结构 + 双层隔离防御 ----------
-- 幂等：重复执行不会破坏已有合规数据。
DO $$
DECLARE
    tenant TEXT;
    schema_name TEXT;
    tbl TEXT;
    tenant_tables TEXT[] := ARRAY[
        'acl_user_role','acl_agent_policy','acl_skill_policy',
        'agent_audit_log','agent_eval_sample'
    ];
BEGIN
    FOREACH tenant IN ARRAY ARRAY['bank-a','bank-b'] LOOP
        schema_name := 't_' || replace(lower(tenant), '-', '_');
        EXECUTE format('CREATE SCHEMA IF NOT EXISTS %I', schema_name);

        -- 登记映射（已存在则刷新）
        EXECUTE format(
            'INSERT INTO public.tenant_schema_registry (tenant_id, schema_name) VALUES (%L, %L) ' ||
            'ON CONFLICT (tenant_id) DO UPDATE SET schema_name = EXCLUDED.schema_name',
            tenant, schema_name);

        FOREACH tbl IN ARRAY tenant_tables LOOP
            EXECUTE format('CREATE TABLE IF NOT EXISTS %I.%I (LIKE public.%I INCLUDING ALL)',
                           schema_name, tbl, tbl);

            -- 幂等自愈：清理历史越权脏行（tenant_id 不匹配本 schema 的旧数据），
            -- 否则下方 CHECK 约束无法建立。全新库/合规数据不受影响。
            EXECUTE format('DELETE FROM %I.%I WHERE tenant_id IS DISTINCT FROM %L',
                           schema_name, tbl, tenant);

            -- 防御 A：schema 归属硬绑定。NULL 也拒绝（CHECK 对 NULL 默认放行）。
            EXECUTE format('ALTER TABLE %I.%I DROP CONSTRAINT IF EXISTS tenant_schema_binding',
                           schema_name, tbl);
            EXECUTE format('ALTER TABLE %I.%I ADD CONSTRAINT tenant_schema_binding ' ||
                           'CHECK (tenant_id IS NOT NULL AND tenant_id = %L)',
                           schema_name, tbl, tenant);

            -- 防御 B：RLS 双条件（行租户匹配 + schema 绑定），owner 同样受约束。
            EXECUTE format('ALTER TABLE %I.%I ENABLE ROW LEVEL SECURITY', schema_name, tbl);
            EXECUTE format('ALTER TABLE %I.%I FORCE ROW LEVEL SECURITY', schema_name, tbl);
            EXECUTE format($pol$
                DROP POLICY IF EXISTS tenant_isolation ON %I.%I;
                CREATE POLICY tenant_isolation ON %I.%I
                    USING (
                        tenant_id = current_setting('app.current_tenant', true)
                        AND current_setting('app.current_schema', true) = %L
                    )
                    WITH CHECK (
                        tenant_id = current_setting('app.current_tenant', true)
                        AND current_setting('app.current_schema', true) = %L
                    )
            $pol$, schema_name, tbl, schema_name, tbl, schema_name, schema_name);
        END LOOP;
    END LOOP;
END $$;

-- ---------- 3. 初始化每个租户的 ACL 与审计基线（可选，演示用） ----------
INSERT INTO t_bank_a.acl_user_role (tenant_id, user_id, role) VALUES
    ('bank-a','qc-user','QC'), ('bank-a','compliance-officer','COMPLIANCE')
ON CONFLICT DO NOTHING;
INSERT INTO t_bank_a.acl_skill_policy (tenant_id, agent_id, skill_id, mode) VALUES
    ('bank-a','contract-qc-agent','contract_qc','NONE')
ON CONFLICT DO NOTHING;

INSERT INTO t_bank_b.acl_user_role (tenant_id, user_id, role) VALUES
    ('bank-b','qc-user','QC'), ('bank-b','compliance-officer','COMPLIANCE')
ON CONFLICT DO NOTHING;
INSERT INTO t_bank_b.acl_skill_policy (tenant_id, agent_id, skill_id, mode) VALUES
    ('bank-b','contract-qc-agent','contract_qc','NONE')
ON CONFLICT DO NOTHING;
