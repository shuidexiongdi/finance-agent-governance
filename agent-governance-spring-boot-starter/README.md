# agent-governance-spring-boot-starter

金融智能体**治理层** Spring Boot Starter。它不是一个独立部署的服务，而是嵌入每个场景应用的内部 Starter——权限、审计、HITL 必须和 Agent 同进程、同链路，否则 traceId、上下文和工具拦截都会断。

AgentScope / LangGraph 负责"让 Agent 跑起来"，本 Starter 负责"让它合规地跑"。

## 一、已经实现的治理能力

| 模块 | 包 | 能力 |
|---|---|---|
| 身份上下文 | `context` | JWT → tenantId/userId/channel/sessionId/roles，ThreadLocal + MDC，traceId 贯穿全链路 |
| 工作区隔离 | `workspace` | tenant+scenario 两级目录，正则校验防路径穿越；memory namespace 独立派生 |
| 意图路由 | `intent` | 改写 → NER → 意图树（最长模式命中）→ LLM 规划兜底；决策路径入审计 |
| 三级权限 | `acl` | User-Agent-Skill；NONE / FILTER / REJECT；配置版本变化自动失效缓存 |
| 人工介入 | `hitl` | `@Sensitive` 切面挂起、Redis 幂等键、审批回调、断点恢复；角色从 JWT 上下文取 |
| 审计 | `audit` | 结构化 JSON + 审计表双通道；身份证/银行卡脱敏；参数只存 SHA-256 摘要 |
| 配置版本 | `config` | Redis Pub/Sub 热更新、版本号、灰度、一键回滚 |
| 评测 | `eval` | 独立 logger + 评测表，支撑准确性/合规拒答/工具调用正确率门禁 |
| 输入安全 | `security` | Prompt 注入 / 敏感词 / 内容审核，PASS/WARN/BLOCK，策略从配置中心热更新，命中写审计 |
| 统一执行管线 | `runtime` | `AgentInvocationPipeline` + 有序 Hook 链（安全→治理前置→观测→评测→指标→审计），阻断后可停止后续 Hook |
| 可观测性 | `observability` | BizLogger 双模输出、分层 Prometheus 指标、Agent 五阶段生命周期观测、traceId/spanId 跨异步线程 |
| 多租户隔离（阶段三） | `tenant` | schema-per-tenant 动态数据源路由 + PG RLS 纵深防御 + Redis key 租户前缀；白名单与 fail-closed |

### 阶段三：多租户隔离配置

开启 `agent.governance.tenant.enabled=true` 后，`TenantIsolationAutoConfiguration` 装配：
- `TenantSchemaResolver`：tenantId → schema 映射（白名单 + 字符校验 + 大小写归一化）。
- `TenantRoutingDataSource`：按当前 `AgentContext.tenantId` 路由到独立连接池（业务需提供 `tenantDataSources` Map）。
- `tenantScopedRedis`：Redis key 自动加 `tenant:{tenantId}:` 前缀，供 `ApprovalService` 等敏感组件注入；治理配置 Pub/Sub 仍全局广播。

```yaml
agent:
  governance:
    tenant:
      enabled: true
      schema-prefix: "t_"
      default-schema: "public"
      redis-key-prefix: "tenant:"
      fail-closed: true
      tenants: [bank-a, bank-b]
```

完整初始化（建 schema + RLS + ACL 基线）见 `src/main/resources/db/pg-schema-per-tenant.sql`。
数据库方言：`JdbcEvalArtifactStore` 自动探测（PG 用 `ON CONFLICT`，H2 用 `MERGE KEY`，其他用 UPDATE-then-INSERT）。

### 分层指标落地进度

`LayerType` 定义六层（access / presentation / intent / execution / tool / knowledge），指标命名统一为
`agent.governance.<layer>.<event>.<suffix>`，带 `layer / scenario / outcome` 等标签。当前已落地 **access 层**与 **execution 层**。

**access 层**（接入层）由 `TenantContextFilter` 在身份解析入口统一埋点，401 拒绝分支同样闭合：

| 指标 | 含义 | 标签 |
|---|---|---|
| `access_request_count_total` | 接入请求总量 | scenario / outcome |
| `access_request_duration_seconds` | 接入请求耗时（count/sum/max） | scenario / outcome |
| `access_blocked_count_total` | 鉴权拒绝次数 | reason / scenario |
| `access_decision_count_total` | 鉴权结果分布 | decision / scenario / outcome |
| `access_request_active` | 在途请求数（gauge，配平可观测泄漏） | layer |

`decision` 标签取 `authenticated / anonymous / denied`，401 拒绝记 `reason=unauthorized`。
`TenantContextFilter` 保留旧三参构造器（无指标，兼容已有子类），四参构造器注入 `MetricsRegistry` 后启用埋点。

**execution 层**（执行层）由 `LayerMetricsHook` 在管线终态统一埋点（注入拦截走 `onError` 路径同样闭合）：

| 指标 | 含义 | 标签 |
|---|---|---|
| `execution_invocation_count_total` | 调用总数（既有） | scenario / outcome |
| `execution_invocation_duration_seconds` | 调用耗时分布（既有） | scenario / outcome |
| `execution_invocation_error_count_total` | 异常计数（既有） | code |
| `execution_stage_count_total` | 各阶段执行次数 | stage / scenario / outcome |
| `execution_stage_duration_seconds` | 各阶段耗时分布（count/sum/max） | stage / scenario / outcome |
| `execution_blocked_count_total` | 拦截次数 | reason / scenario |
| `execution_decision_count_total` | 决策分布 | decision / scenario / outcome |

`stage` 标签覆盖 `input.security / intent / acl / entry / llm / tool` 等阶段。

**六层现已全部落地**。四层采用"在真实入口埋点"策略——某层未被调用时不记指标，保证数据与真实调用一致：

**intent 层**（意图路由）在 `IntentRouter.route()` 入口埋点：

| 指标 | 含义 | 标签 |
|---|---|---|
| `intent_route_count_total` | 路由次数 | scenario / outcome |
| `intent_route_duration_seconds` | 路由耗时分布 | scenario / outcome |
| `intent_decision_count_total` | 路由决策分布（matched / llm-planned / unmatched） | decision / scenario / outcome |
| `intent_blocked_count_total` | 未命中拦截 | reason=unmatched / scenario |

**tool 层**（工具调用）在 `SkillPermissionGuard.assertExecutable()` 放行点埋点：

| 指标 | 含义 | 标签 |
|---|---|---|
| `tool_call_count_total` | 工具调用校验次数 | scenario / outcome |
| `tool_call_duration_seconds` | 校验耗时分布 | scenario / outcome |
| `tool_decision_count_total` | 放行决策（allowed / denied） | decision / scenario / outcome |
| `tool_blocked_count_total` | 越权拦截 | reason=acl_denied / scenario |

**knowledge 层**（知识/记忆）在 `MemoryHook` 扩展点埋点：

| 指标 | 含义 | 标签 |
|---|---|---|
| `knowledge_memory_write_count_total` | 记忆写入次数 | scenario / outcome |
| `knowledge_memory_write_duration_seconds` | 写入耗时分布（no-op 扩展点为 0） | scenario / outcome |

**presentation 层**（结果呈现）由 `PresentationMetricsHook` 在管线终态埋点，`skipWhenBlocked=false`（阻断请求同样是一种呈现结果）：

| 指标 | 含义 | 标签 |
|---|---|---|
| `presentation_response_count_total` | 呈现次数 | scenario / outcome |
| `presentation_response_duration_seconds` | 端到端呈现耗时 | scenario / outcome |
| `presentation_decision_count_total` | 最终判定分布（pass/fail/rejected/denied…） | decision / scenario / outcome |
| `presentation_hitl_count_total` | 需人工复核的呈现 | scenario / outcome |
| `presentation_blocked_count_total` | 阻断呈现 | reason / scenario |

`presentation` 的 HITL 判定：业务侧可设置 attribute `presentation.hitl=true`（如结论真正挂起审批），或风险等级 ≥ HIGH 自动记入。**接入新场景只需在各自层入口调用 `MetricsRegistry` 的同名方法**，命名与标签体系保持一致即可。

## 二、前置条件

- JDK 17+、Spring Boot 3.x
- PostgreSQL（权限表、审计表、评测表）
- Redis（审批挂起、配置 Pub/Sub）
- 全行统一网关注入 JWT（本 Starter 默认用 HMAC JWT，生产可实现 `JwtTokenParser` 接统一认证）

## 三、集成步骤

### 1. 引入依赖

```xml
<dependency>
  <groupId>com.bank.agent</groupId>
  <artifactId>agent-governance-spring-boot-starter</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

### 2. 建表

执行 `src/main/resources/governance-schema.sql`：
`acl_user_role`、`acl_agent_policy`、`acl_skill_policy`、`agent_audit_log`、`agent_eval_sample`。

### 3. 配置

复制 `src/main/resources/application-example.yml` 到业务应用，重点替换 `${JWT_SECRET}`、`${DB_PASSWORD}`、`${REDIS_PASSWORD}`。
`JWT_SECRET` 至少 32 字节，生产从 KMS 注入。

### 4. 初始化权限数据与意图树

```sql
INSERT INTO acl_agent_policy(tenant_id, agent_id, mode) VALUES ('t1','wealth-agent','NONE');
INSERT INTO acl_skill_policy(tenant_id, agent_id, skill_id, mode)
VALUES ('t1','wealth-agent','payment.transfer','REJECT');
INSERT INTO acl_user_role(tenant_id, user_id, role)
VALUES ('t1','u1','RISK_MANAGER');
```

意图树默认读 `classpath:intent-tree.yaml`，可从配置中心发布新版本覆盖（见第 7 步）。

### 5. 在场景应用里走统一执行管线

阶段一后，场景应用不再直接调用 `governance.preflight()` / `agent.call()`，而是统一走 `AgentInvocationPipeline`：
输入安全、意图路由、权限、审计、评测、指标、观测都由 Hook 自动完成，无法绕过。

```java
@Service
public class WealthScenario {
    private final AgentInvocationPipeline pipeline;
    private final HarnessAgent agent;

    public Answer answer(String query) {
        InvocationRequest request = InvocationRequest.builder()
                .agentId("wealth-agent")
                .scenario("wealth_summary")
                .query(query)
                .attribute("security.input", query) // 输入安全检查的真实文本
                .skills(List.of("wealth.summary"))
                .build();

        InvocationResult result = pipeline.invoke(request, ctx -> {
            return agent.call(query, RuntimeContext.builder()
                    .sessionId(AgentContextHolder.require().threadKey())
                    .build()).block().getTextContent();
        });

        if (result.blocked()) {
            return Answer.refuse("请求被治理层阻断: " + result.blockReason());
        }
        return Answer.of(String.valueOf(result.value()));
    }
}
```

被阻断时管线抛 `InputSecurityException`（BLOCK）或由前置 Hook 标记 `blocked`；应用层捕获后转成业务拒绝结果即可。

### 6. 敏感工具加注解

```java
@Sensitive(value = "credit.limit_change", level = RiskLevel.HIGH,
           approverRole = "RISK_MANAGER", reason = "信用卡额度调整")
@Tool(name = "credit.limit_change")
public void changeLimit(ApprovalReq req) { ... }
```

流程：切面写 Redis 挂起记录 → 抛 `ApprovalRequiredException` → 接入层返回审批卡片 →
审批人调用 `POST /agent/governance/approvals/{id}/decide` → 用同一 threadId 重跑 →
命中幂等键放行。**注解所在方法的副作用必须幂等**（用 upsert，不用 create）。

### 7. 配置热更新与回滚

```bash
# 发布新版本（意图树 / 提示词 / 权限规则等，key 任意）
curl -X POST localhost:8080/agent/governance/config/publish \
  -H 'Content-Type: application/json' \
  -d '{"entries":{"intent-tree":"intents:\n  - id: ..."},"grayTenants":["t1"]}'

# 查看当前版本
curl localhost:8080/agent/governance/config/current

# 回滚（产生新版本号，各 Pod 同步生效）
curl -X POST localhost:8080/agent/governance/config/rollback
```

管理端点必须放在独立管理端口 + 行内 RBAC 之后，禁止对客暴露。

## 四、可扩展点

| 接口 | 用途 |
|---|---|
| `JwtTokenParser` | 接行内统一认证 / OAuth2 验签 |
| `NerExtractor` | 金融实体识别（卡号、产品名、机构名） |
| `QueryRewriter` | 问题改写、同义词归一 |
| `LlmPlanner` | 长尾问题基于 SKILL.md 自主规划；高风险必须留在意图树 |
| `PermissionRepository` | 接行内 IAM / 权限中台 |
| `EvalHook` | 接行内评测平台 |
| `RiskScorer` | 替换正则词典为小模型/行内内容审核引擎 |
| `SecurityPolicyRepository` | 接行内策略中心，支持租户级覆盖 |
| `InvocationHook` | 注入自定义拦截点；order 决定 before/after 顺序 |
| `BizLoggerProvider` | 结构化业务事件输出到日志平台/消息队列 |
| `HookLogFormatter` | 自定义 Hook 事件字段提取 |
| `AgentHookProvider` | 批量注册自定义 Hook |

所有 Bean 都带 `@ConditionalOnMissingBean`，自定义实现自动覆盖默认实现。

## 五、上线验收红线

1. 审计完整率 **100%**（traceId 从网关贯穿到工具，日志留存不低于业务存续期）
2. 越权拦截率 **100%**（FILTER 不可见、REJECT 抛异常）
3. 高风险场景人工终审覆盖率 **100%**
4. 配置变更可回滚率 **100%**
5. 审批恢复后无重复副作用（幂等键生效）

## 六、部署提醒

- 低/中风险场景可共享一套 Starter 实例，靠 tenantId + threadKey + namespace 逻辑隔离。
- 资金交易、信贷审批、核保等高风险场景应独立实例 + 独立数据库，并强制人工终审。
- 不要把本地 `MEMORY.md` 和数据库 LTM 双写，长期事实统一落 PG/pgvector。
- `audit.enabled` 关闭时审计不落库；生产必须保持开启。审计落库异常会打 ERROR 日志，需接告警。

## 七、验证

```bash
mvn clean test   # 7 个核心逻辑单测：threadKey 隔离、工作区隔离、路径穿越拦截、摘要脱敏、
                 # 正常输入放行、中文注入阻断、英文注入阻断
```
