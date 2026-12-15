-- demo 数据：两个租户，合规审批角色
MERGE INTO acl_user_role (tenant_id, user_id, role) KEY(tenant_id, user_id, role)
VALUES ('bank-a', 'qc-user', 'QC');
MERGE INTO acl_user_role (tenant_id, user_id, role) KEY(tenant_id, user_id, role)
VALUES ('bank-a', 'auditor-1', 'COMPLIANCE');
MERGE INTO acl_user_role (tenant_id, user_id, role) KEY(tenant_id, user_id, role)
VALUES ('bank-b', 'auditor-2', 'RISK_MANAGER');

MERGE INTO acl_agent_policy (tenant_id, agent_id, mode) KEY(tenant_id, agent_id)
VALUES ('bank-a', 'quality-inspect', 'NONE');
MERGE INTO acl_agent_policy (tenant_id, agent_id, mode) KEY(tenant_id, agent_id)
VALUES ('bank-b', 'quality-inspect', 'NONE');

MERGE INTO acl_skill_policy (tenant_id, agent_id, skill_id, mode) KEY(tenant_id, agent_id, skill_id)
VALUES ('bank-a', 'quality-inspect', 'qc.contract_review', 'NONE');
MERGE INTO acl_skill_policy (tenant_id, agent_id, skill_id, mode) KEY(tenant_id, agent_id, skill_id)
VALUES ('bank-b', 'quality-inspect', 'qc.contract_review', 'NONE');
