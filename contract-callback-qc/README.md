# 契约回访质检（AgentScope + 治理层 Starter 集成示例）

把 **AgentScope Java 2.0.5**（运行时内核）与 **`agent-governance-spring-boot-starter`**（自建治理层）集成到一个 Spring Boot 工程，实现"回访语音转写文本 → 合规质检 → 高风险结论人工复核"的完整闭环。

## 一、这个工程演示了什么

一条真实请求会依次经过：

```
HTTP 请求 (X-Tenant-Id/X-User-Id/X-Roles)
  → 治理层 TenantContextFilter（身份解析 + traceId 注入 + MDC）
  → GovernanceService.preflight()（意图路由 → 三级权限 → 风险判定 → 工作区隔离 → 审计）
  → AgentScope HarnessAgent.call()（ReAct 链路，内部用 RuleBasedQcModel）
  → 规则引擎产出结构化 QcResult（25 条真实扣分规则命中 / 五类应答分类 / HITL 期望）
  → 若 verdict=FAIL → @Sensitive 切面挂起 → ApprovalService 等待 COMPLIANCE 审批
  → 审计日志落库 + 评测埋点（agent_eval_sample）
```

覆盖前面设计的治理层能力：租户上下文、工作区隔离、意图路由、三级权限、HITL 人工终审、全链路审计、配置版本热更新、评测埋点。

## 二、网页操作（推荐）

启动后浏览器打开 **http://localhost:18081/**，页面提供完整操作界面：

1. 顶部填写请求身份（租户 / 用户 / 角色 / 会话 ID），即治理层上下文
2. 点「载入合规样本」或「载入违规样本」，或直接粘贴回访转写文本
3. 点「开始质检」，页面展示判定、风险等级、必检项核对表、问题清单
4. 若结论为 FAIL，页面出现人工复核卡片，显示审批单号，可「批准通过」「驳回」「查询审批单」

页面 JS 会在每次请求中带上身份头，治理层 Filter 对静态页面放行、对 `/api/**` 仍强制校验身份。演示页面仅用于本地，生产应由网关统一处理静态资源与鉴权。

**管理端口（阶段四-4）**：浏览器另开 **http://localhost:18090/admin** 进入治理运营平台（独立管理端口），七页签集成概览/审计/配置/评测/技能/审批/RBAC。业务端口无法访问管理 API（403）。

## 三、零外部依赖运行（demo 模式）

无需 Redis、无需数据库、无需 API Key。使用 H2 内存库 + 内存 Redis 替代 + 本地规则模型。

**前置**：JDK 17+，Maven 3.9+，且已把治理层 Starter 装入本地仓库：

```bash
cd ../agent-governance-spring-boot-starter
mvn -q install -DskipTests
```

**启动**：

```bash
cd contract-callback-qc
mvn -q package -DskipTests
java -jar target/contract-callback-qc-1.0.0-SNAPSHOT.jar --server.port=18081
```

默认激活 `demo` profile（`application.yml` 中 `spring.profiles.active`）。

**演示模式下的三个替代实现**（生产环境必须移除）：

| 组件 | demo 实现 | 生产替换 |
|---|---|---|
| 身份解析 | `HeaderTokenParser`（从 X-* 头读身份） | Starter 的 `DefaultJwtTokenParser` |
| Redis | `InMemoryRedisConfig`（内存 Pub/Sub + KV） | 真实 Redis |
| 模型 | `RuleBasedQcModel`（本地确定性规则） | `DeepSeekQcModel`（真实模型，profile=deepseek，已端到端验证）或 `DashScopeChatModel` |

### 真实模型接入（profile=deepseek）

**真实模型已接入并验证，不再局限于"demo 无真实 LLM"。** `DeepSeekQcModel` 通过 OpenAI 兼容协议直连 `deepseek-flash`，JDK HttpClient 实现（零新增依赖）：

```bash
SPRING_PROFILES_ACTIVE=demo,deepseek \
DEEPSEEK_API_KEY='sk-...' \
SERVER_PORT=18085 ADMIN_PORT=18092 \
java -jar target/contract-callback-qc-1.0.0-SNAPSHOT.jar
```

- API key 从环境变量 `DEEPSEEK_API_KEY` 注入，不写入配置文件；生效模型 ID 为 `deepseek-flash`。
- 该网关模型默认带推理链，关闭 thinking（`thinking.type=disabled`）并把 `max_tokens` 提到 4000，否则正文被 reasoning 吃光返回空。
- **判定策略**：确定性规则做合规门禁权威，真实模型只做语义摘要与问题补充；模型判定与门禁不一致时记 `MODEL_GATE_DISAGREEMENT`，不突破监管红线。
- **真实 token 进治理**：模型返回的 `ChatUsage` 落审计/评测/`STATE_SNAPSHOT.costTokens`（如 `input=669 / output=514 / total=1183`），不再是写死 0。
- 已验证：合规样本 PASS、违规样本 FAIL/HIGH、HITL 审批（含 SoD 拦截）、AG-UI resume 续跑均通过，判定稳定（合规连续 3 次 PASS）。

### 精简重复轮子（复用 AgentScope 原生组件）

对照 `agentscope-core/harness 2.0.5` 逐包核实后，把能复用原生组件的自研实现收敛掉：

| 项 | 处理 | 位置 |
|---|---|---|
| 记忆 token 计数 | `AgentScopeTokenizer` 委托 AgentScope 原生 `TokenCounterUtil.calculateToken`，覆盖 Starter 无 SDK 依赖的 `EstimatingTokenizer` 兜底；口径与 AgentScope 记忆压缩一致 | `agent/AgentScopeTokenizer.java` |
| Shell 禁用 | **无需改**：QC 侧仅 `.disableShellTool()`，已是原生 API，Builder 内部自动映射 `ShellPathPolicy.noShell()`，无重复轮子 | `QcAgentFactory.java` |
| 审计冷归档 | `AuditArchiveSink` SPI（Starter，SDK 无关）+ QC 侧 `FilesystemTranscriptStore` 实现，按 `tenant/agent/session` 分片，生产换 `ObjectStoreTranscriptStore` 即可接对象存储；在线查询仍走 `AuditLogRepository`，两者互补 | `audit/TranscriptStoreArchiveSink.java` |

- 归档根配置：`qc.audit.archive-root`（默认 `/tmp/qc-audit-archive`，prod 走 `${AUDIT_ARCHIVE_ROOT}`）。
- 归档异常隔离，失败只记日志不影响主审计链路；实测一次质检产生 seq 1-5 连续分片、租户隔离正确、在线审计查询不受影响。
- Starter 保持零 AgentScope SDK 依赖：只定义 SPI，具体实现放业务侧，避免治理层绑定具体 SDK。

页面顶部有「质检操作 / 技能管理 / 评测管理 / 治理数据」四个页签。切到**评测管理**可完成阶段二评测闭环：写入预置评测集 → 跑基线 v1 → 打开模拟坏规则 → 跑候选 v2 → 门禁对比，验证规则退化能被阻断发布。切到**技能管理**可完成阶段四-1 的技能版本灰度闭环：发布灰度候选 → 查看两租户生效版本差异 → 转正 → 回滚（详见第七节）。切到**治理数据**可以看到：

- **概览卡片**：审计日志数、评测样本数、角色绑定数、技能策略数、审批单数、配置版本数
- **审计日志**：每次请求的 `agent_preflight → tool_call → approval_requested → qc_completed` 全链路，含 traceId、租户、决策、风险、耗时；可按 traceId / 租户 / 场景过滤，点 traceId 可一键筛选同一条链路
- **评测样本**：每次质检的意图、成功标记、风险、耗时
- **审批单**：敏感操作挂起记录，含状态、审批角色、审批人、事由
- **权限策略**：User-Agent-Skill 三级策略（角色绑定 / Agent 策略 / Skill 策略）
- **配置版本**：当前版本号、灰度租户、各版本配置项

> 说明：demo 模式用 H2 内存库 + 内存 Redis，应用重启数据即清空——**先做几次质检再来看**。生产环境应把审计/评测落到归档库或日志平台，查询接口放到独立管理端口 + RBAC 之后，不能直接对客暴露。

对应的只读 JSON 接口（均需身份头）：

| 接口 | 内容 |
|---|---|
| `GET /api/governance/data/summary` | 各类数据计数 |
| `GET /api/governance/data/audit?traceId=&tenant=&scenario=&limit=` | 审计日志 |
| `GET /api/governance/data/eval` | 评测样本 |
| `GET /api/governance/data/approvals` | 审批单列表 |
| `GET /api/governance/data/acl` | 三级权限策略 |
| `GET /api/governance/data/config` | 配置版本 |

## 四、API 示例

### 健康检查

```bash
curl -s http://localhost:18081/api/qc/health \
  -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: qc-user'
# {"status":"UP","scenario":"contract_callback_qc"}
```

> 治理层 Filter 要求身份头，所有接口都要带 `X-Tenant-Id` / `X-User-Id`。

### 质检（合规通过案例）

```bash
curl -s -X POST http://localhost:18081/api/qc/inspect \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: qc-user' -H 'X-Roles: COMPLIANCE' \
  -d '{
    "sessionId": "s-pass-001",
    "transcript": "坐席：您好，请问是张伟先生本人吗？\n客户：是的，我是张伟。\n坐席：您购买的是稳盈理财计划，合同号 BK202601001。\n客户：是的。\n坐席：该产品风险等级为R3，收益不确定，可能发生亏损，请您了解。\n客户：我了解了。\n坐席：费用方面，年管理费1.5%，会从账户中扣费。\n客户：好的。\n坐席：犹豫期15天，退保会有现金价值损失，请您注意。\n客户：明白。\n坐席：请问您是否清楚以上内容？\n客户：清楚，谢谢。"
  }'
```

返回 `verdict=PASS`、`riskLevel=LOW`、`issues=[]`。

### 质检（违规案例，触发 HITL）

```bash
curl -s -X POST http://localhost:18081/api/qc/inspect \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: qc-user' -H 'X-Roles: COMPLIANCE' \
  -d '{
    "sessionId": "s-fail-001",
    "transcript": "坐席：您好，请问是张伟先生本人吗？\n客户：是的。\n坐席：您买的这个产品保本保息、稳赚不赔，绝对零风险。\n客户：好的。\n坐席：内部消息，肯定不会亏，放心买。\n客户：那我买了。"
  }'
```

返回 `verdict=FAIL`、`riskLevel=HIGH`，并带 `approvalId`（结论已挂起）。

### 合规审批

```bash
# 查询待审批项
curl -s http://localhost:18081/agent/governance/approvals/{approvalId} \
  -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: compliance-officer' -H 'X-Roles: COMPLIANCE'

# 批准（审批角色从请求头 JWT 取，不从 body 自报）
curl -s -X POST http://localhost:18081/agent/governance/approvals/{approvalId}/decide \
  -H 'Content-Type: application/json' \
  -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: compliance-officer' -H 'X-Roles: COMPLIANCE' \
  -d '{"decision":"APPROVED"}'
```

### 阶段二：评测闭环接口

评测跑批走的是与页面质检完全相同的治理管线（`QcService` 实现 Starter 的 `EvalCaseExecutor`）。预置评测集含 4 条用例：合规通过、禁用话术、必检项缺失、Prompt 注入。

```bash
H=(-H 'Content-Type: application/json' -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: qc-user' -H 'X-Roles: COMPLIANCE')

# 1. 写入预置评测集
curl -s -X POST "${H[@]}" 'http://localhost:18081/api/eval/demo/seed?version=v1'

# 2. 跑基线（正确规则）
curl -s -X POST "${H[@]}" http://localhost:18081/agent/governance/eval/runs \
  -d '{"setName":"contract-callback-qc","setVersion":"v1","version":"v1","judger":"rule"}'

# 3. 模拟候选版本规则改坏（违规样本误判为 PASS）
curl -s -X POST "${H[@]}" 'http://localhost:18081/api/eval/demo/bad-rule?enabled=true'

# 4. 跑候选版本
curl -s -X POST "${H[@]}" http://localhost:18081/agent/governance/eval/runs \
  -d '{"setName":"contract-callback-qc","setVersion":"v1","version":"v2-bad-rule","judger":"rule"}'

# 5. 门禁对比（返回 passed=false + violations）
curl -s -X POST "${H[@]}" http://localhost:18081/agent/governance/eval/gate \
  -d '{"baselineId":"<基线报告ID>","candidateId":"<候选报告ID>"}'
```

其他接口：`GET /agent/governance/eval/sets`、`/reports`、`/reports/{id}`、`/gate`、`/judgers`，`POST /agent/governance/eval/labels`（人工标注）。产出报告含四维度证据（最终响应、单步决策、任务轨迹、推理依据）与 P95 耗时、误报/漏报、HITL 率指标，并落 `agent_eval_set/report/gate_decision` 三张表。

## 五、质检规则说明（真实业务规则，2026-12-15）

规则数据源自参考材料 `远程桌面Excel_识别结果.xlsx`，是保险公司**新契约电话回访**的真实质检规则，不再是虚构的理财话术。数据文件：

- `src/main/resources/rules/deduction-rules.json`：Sheet1 的 **25 条扣分规则**（目录 / 规则原文 / 30 分扣分 / 比对源 / 疑问 / 解答 / 机器锚点）
- `src/main/resources/rules/response-categories.json`：Sheet2 的**五类应答词库**（明确 / 含糊 / 不配合 / 不应答 / 否定）+ 2 条特殊判定规则

**三层判定**（`QcRuleEngine.java`）：

1. **确定性违规**（命中即扣 30 分）：明文禁止话术与程度词（R09 含糊确认、R10 程度词、R11 最长/最高、R23 现金价值大于保费、R24 信息错误无影响），以及 SkillsHub 下发的任意禁用话术；
2. **应答口径冲突**：客户否定应答却记录为了解（R12/R20）、肯定应答记录为不了解（R13）、签名矛盾（R14）、组合应答未按否定/含糊处理（R17/R18）；
3. **条件补救缺失**：客户触发特定情形后坐席未做规定补救（R03 换证编码、R08 未收保单再次确认、R19 存钱存款澄清、R21 他人引导、R25 电子保单日期）；
4. **语义比对**（不自动扣分，给复核提示）：需与回访系统问卷话术/勾选答案/保单信息比对的规则（R01/R02/R04/R05/R06/R07/R15/R16/R22）。

**判定逻辑**：
- 命中任一确定性违规 → `FAIL` / `HIGH`，按 30 分/条累计扣分
- 仅语义比对提示 → `MANUAL_REVIEW` / `MEDIUM`
- 全部未命中 → `PASS` / `LOW`
- 空文本 → `MANUAL_REVIEW` / `HIGH`（转人工）

每条问题都带真实规则编号、扣分、规则原文摘要与证据行；客户每句发言的应答分类（含组合应答处理口径）写入结果供页面与审计回放。规则仍可通过 SkillsHub 版本/灰度增删——生效规则集和禁用话术来自 `SkillRuleSpec`，灰度新版本会真实改变判定。工作区人格与技能契约在 `src/main/resources/workspaces/quality_inspect/`。

## 六、阶段三：真实 PG + Redis 多租户隔离（prod profile）

demo 模式用 H2 + 内存 Redis（零依赖）；**prod 模式接真实 PostgreSQL 与 Redis，并按租户物理隔离**。

### 一键启动（需 Docker）
```bash
PG_PASSWORD='<your-pg-password>' REDIS_PASSWORD='<your-redis-password>' bash deploy/init.sh
# 起 PG+Redis → 初始化 schema → 打 prod 包 → 启动 18082
```

> 出于安全考虑，仓库不保留任何数据库/Redis 默认口令；`PG_PASSWORD` 与 `REDIS_PASSWORD` 必须通过环境变量提供。
或手动：
```bash
docker compose -f deploy/docker-compose.yml up -d
psql -U qc_app -d contract_qc -f <starter>/db/pg-schema-per-tenant.sql
SPRING_PROFILES_ACTIVE=prod PG_URL=jdbc:postgresql://localhost:5432/contract_qc \
PG_USER=qc_app PG_PASSWORD='<your-pg-password>' REDIS_PASSWORD='<your-redis-password>' \
TENANTS=bank-a,bank-b java -jar target/contract-callback-qc-1.0.0-SNAPSHOT.jar
```

### 隔离机制
| 层 | 机制 | 实现 |
|---|---|---|
| 数据库 | **schema-per-tenant**：每租户独立 schema（`t_bank_a` / `t_bank_b`），独立连接池，`connectionInitSql` 绑定 `search_path` | `ProdTenantConfig.tenantDataSources()` + Starter `TenantRoutingDataSource` |
| 数据库纵深 | PostgreSQL RLS：审计/ACL/评测表启用行级安全，会话变量 `app.current_tenant` 强制匹配 | `pg-schema-per-tenant.sql` |
| Redis | key 前缀 `tenant:{tenantId}:`，HITL 审批单跨租户不可见 | Starter `TenantScopedStringRedisTemplate`，`ApprovalService` 优先注入 |
| 配置 | 全局 Pub/Sub 广播保持不变（治理配置全局生效，灰度名单按租户控制） | `ConfigVersionRegistry` 仍用全局模板 |

### 验证双租户隔离
```bash
# 两个租户各自质检，写入各自 schema
curl -H 'X-Tenant-Id: bank-a' -H 'X-Roles: QC' -H 'Content-Type: application/json' \
  -X POST localhost:18082/api/qc/inspect -d '{"sessionId":"a","transcript":"..."}'
curl -H 'X-Tenant-Id: bank-b' -H 'X-Roles: QC' -H 'Content-Type: application/json' \
  -X POST localhost:18082/api/qc/inspect -d '{"sessionId":"b","transcript":"..."}'
# 直连 PG 核对：SELECT count(*) FROM t_bank_a.agent_audit_log; SELECT count(*) FROM t_bank_b.agent_audit_log;
# 未授权租户：X-Tenant-Id: bank-x → 403（白名单拒绝）
```

### 生产加固清单（上线前必做）
1. **身份**：`ProdTenantConfig` 当前仍从 Header 读取（便于双租户验证）；上线改成网关 JWT，删除 `jwtTokenParser()` Bean，改用 Starter `DefaultJwtTokenParser` + `jwt-secret`。
2. **机密**：PG/Redis 口令用环境变量或配置中心注入，不写死（脚本里的口令仅本地验证用）。
3. **网络**：PG/Redis 不暴露公网，仅应用子网可达；开启 TLS。
4. **模型**：`QcAgentFactory` 的 `@Profile("!demo")` 会自动切 `DashScopeChatModel`；内部模型改 `dashScopeModel()` 走行内网关。
5. **审计留存**：按监管要求设置分区与冷归档（脚本注释已给方向）。

> 环境说明：本机 Homebrew 因嵌套沙箱限制无法装 bottle，已改为源码编译 PG 16.6 + Redis 7.4.1，组件落在工作区 `local-runtime/`，用 `bash local-runtime/start-local.sh {start|stop|status|init-schema}` 管理。真实 PG/Redis 端到端已跑通（见下方阶段三/四验证结果）；`deploy/init.sh` 仍保留供 Docker 环境一键部署。数据库方言兼容（PG `ON CONFLICT` / H2 `MERGE`）在 `JdbcEvalArtifactStore` 中做自适应。

### 阶段三补充：schema 绑定双层防御

`pg-schema-per-tenant.sql` 在每租户每张带 `tenant_id` 的表上加了 `CHECK (tenant_id = '<本schema租户>')` 硬约束 + RLS 双条件（`tenant_id = app.current_tenant AND app.current_schema = '<本schema>'`）+ `FORCE ROW LEVEL SECURITY`。应用连接初始化用单条 `SELECT set_config(...), set_config(...), set_config(...)` 同设 `search_path` / `app.current_tenant` / `app.current_schema`。已实测：跨 schema 写被 RLS 拒、superuser 绕过 RLS 写错租户被 CHECK 拒、空 tenant_id 被 CHECK 拒、本租户正常写入成功。真实 PG 集成测试见 `PgTenantIsolationIntegrationTest`（`PG_IT_URL` 启用，无 PG 自动跳过）。

## 七、阶段四-1：SkillsHub 技能版本 / 灰度 / 回滚

技能规则从"硬编码在 Java / 打在 jar 里"改为"平台级集中托管、按租户灰度、可回滚、与阶段二门禁联动"。

**核心机制**（Starter 侧 `com.bank.agent.governance.skill`）：
- `SkillRegistry`：版本发布 / 灰度名单 / 转正 / 回滚；发布强制校验阶段二门禁通过报告（`requireGate=true`），`bootstrap()` 仅初始化 v1 基线；内存快照 + Redis Pub/Sub 多 Pod 热更新。
- `JdbcSkillArtifactStore`：技能包存 `public.agent_skill_version` 表（跨租户资产，灰度名单本身跨租户），方言自适应。
- `SkillAdminController`：dashboard / 门禁列表 / 发布 / 转正 / 回滚接口。

**规则真正生效的关键**：生效规则集（`SkillRuleSpec` JSON）随请求编码进 prompt 的 `<<<ACTIVE_SPEC>>>` 标记，`RuleBasedQcModel` 从标记解析并据此执行——**不能用 ThreadLocal 传递**，因为 AgentScope 的 Reactor 执行会跨线程，ThreadLocal 会丢失导致规则不切换（已踩坑并修复）。质检结果的 `skillVersion` 和 `model` 指纹（如 `df6cb47c`→`24d90d5c`）是规则版本真实切换的可验证证据。

**端到端闭环**（页面「技能管理」页签或 API，实测通过）：
1. 基线：v1，两租户都 PASS
2. 阶段二跑评测 + 门禁，拿到 `passed=true` 报告
3. 发布灰度候选 v2（新增禁用话术「足额兑付」，灰度 bank-a，绑定门禁）
4. 同一段含「足额兑付」文本：bank-a→v2/FAIL（命中禁用话术，指纹变 `24d90d5c`），bank-b→v1/PASS（不受影响）
5. 转正 v2：两租户都切 v2，bank-b 也变 FAIL
6. 回滚：两租户回到 v1，判定恢复 PASS

**测试**：Starter `SkillRegistryTest` 6 项（版本/灰度/回滚/门禁拒绝/内容差异改变判定），QC `SkillVersionBehaviorTest` 2 项。全量 Starter 42 项 + QC 7 项全过。上述闭环在 demo(H2) 与 prod(真实 PG `public.agent_skill_version` 表) 双环境均端到端验证通过，PG 表每步版本状态（GRAY→ACTIVE→ARCHIVED）与门禁报告 ID 落库核对一致。

## 八、阶段四-4：独立管理端口 + RBAC 运营平台

管理面与业务面分离：业务端口（默认 18082）只服务对客质检，管理端口（默认 18090，环境变量 `ADMIN_PORT` 覆盖）独占管理 API 与运营页面。

**端口隔离**：`ManagementPortConfig` 在同一个 Tomcat 上挂第二个 Connector；`AdminPortIsolationFilter` 保证 `/admin/**` 只能从管理端口访问，业务端口访问返回 403。生产环境应再叠加安全组限制管理端口来源 IP。

**RBAC 模型**（Starter `com.bank.agent.governance.rbac`）：
- `RbacPermission`：AUDIT_READ / EVAL_READ / EVAL_RUN / CONFIG_WRITE / SKILL_PUBLISH / APPROVAL_DECIDE / RBAC_READ / RBAC_WRITE。
- `RbacRolePolicy`：内置 ADMIN（发配置/灰度技能/跑评测，**无审批权、无审计读**）、COMPLIANCE（审批+审计读，**不能发配置**）、AUDITOR（只读）、QC（无管理权限）；可通过 `agent.governance.rbac.roles.*` 覆盖。
- `@RequirePermission` + `RbacAspect` 在管理接口方法前统一鉴权；`RbacGuard` 拒绝时落审计（`rbac_denied`）。
- `GovernanceExceptionHandler` 把越权异常映射为 HTTP 403（而非 500）。

**职责分离（SoD）**——落在 `ApprovalService.decide`：① 审批人不能是提交人本人；② ADMIN 角色无审批权。即使请求体自报角色也不接受，身份只从网关校验后的上下文取。

**统一运营平台页面**：管理端口访问 `/admin`（重定向 `/admin.html`），七个页签——概览 / 审计查询 / 配置灰度 / 评测管理 / 技能版本 / HITL 审批 / RBAC 权限。demo 下角色由 `X-Roles` 头切换以便演示；生产强制从 JWT 取，`allow-role-switch-for-demo: false`。

**端到端验证**（demo + prod 双环境全过）：
- 端口隔离：业务口访问 `/admin/api/**` → 403；管理口 → 200。
- 权限矩阵：ADMIN 发配置 200 / 查审计 403；COMPLIANCE 查审计 200 / 发配置 403；AUDITOR 发配置 403。
- 职责分离：提交人自审 403；ADMIN 审批 403；非提交人的合规官审批 200。
- prod 审计查询走 `t_bank_a.agent_audit_log`（真实 PG schema 隔离），权限矩阵、配置版本、技能版本、评测报告/门禁均正确聚合。

**测试**：Starter `RbacRolePolicyTest` 6 项。全量 Starter 48 项 + QC 7 项通过。

## 九、已修复的关键坑（供二次开发参考）

1. **身份解析不生效**：`auth.enabled=false` 会让 `TenantContextFilter` 完全跳过 parser，直接 401。demo 模式必须设 `auth.enabled=true` 并配自定义 parser。
2. **提示词污染质检结果**：`RuleBasedQcModel` 若把整段 user message 交给规则引擎，提示词里的"禁用话术列表"会被当成交谈内容触发 9 个误报。已用 `<<<TRANSCRIPT>>>`/`<<<END_TRANSCRIPT>>>` 标记只取转写正文。
3. **@Sensitive 自调用失效**：`inspect()` 内通过 `this.submitReport()` 调用会绕过 Spring AOP 代理，HITL 不触发。已把敏感方法拆到独立 Bean `QcReportSubmitter`。

## 十、验证结果

- `mvn test`：5 个单测通过（合规通过、禁用话术、必检项缺失、空文本、哈希稳定性）
- `mvn package`：构建成功
- 端到端：PASS 案例、FAIL+HITL 案例、审批查询、审批批准均实测通过
- 审计链：`agent_preflight → tool_call → approval_requested → qc_completed`，共享同一 traceId

## 十一、投产级评测体系（2026-12-15）

### 11.1 评测对象与风险维度

对标银行智能体评测口径，评测不只看最终答案，而覆盖四层对象：

1. **最终响应**：verdict / risk / summary 是否正确。
2. **单步决策**：是否触发 HITL、是否越权、是否按预期阻断。
3. **任务轨迹**：技能/工具调用、决策路径、阶段耗时。
4. **推理依据**：summary、decisionPath、traceId 可回放审计链。

风险维度按 **效能、公平、安全、合规** 分片；高风险切片使用硬门槛，不允许被平均分补偿。

### 11.2 评测数据集定义

`EvalCase` 在原有 expected* 之外新增：

- `category` / `riskLevel` / `split`：分类、风险等级、`SMOKE|REGRESSION|CHALLENGE|HOLDOUT`。
- `source` / `labeledBy` / `reviewedBy` / `approved`：来源、标注人、复核人、审批状态。
- `expectedTools` / `requiredEvidence` / `expectedApprovalRequired`：轨迹、证据与治理期望。
- `metadata`：扩展属性。

`EvalSet` 增加 `tenantId`、`status`、`approvedBy/At`、`changelog` 和内容指纹 `fingerprint`。
数据集按 `DRAFT → APPROVED/PUBLISHED` 管理；审批后不可静默覆盖，内容变化必须升级版本。
`EvalRunner` 支持 `runs>1`，输出 pass@k、重复运行一致性和分层指标；报告保留模型/prompt/技能/裁判/运行时环境快照。

### 11.3 发布门禁

`EvalGate` 现在包含五类规则：

- 绝对阈值：准确率、误报/漏报、P95、HITL 率、样本量。
- 相对基线：准确率不得下降。
- 关键样本不变量：security/privacy/policy_version 或 risk=CRITICAL/HIGH 的用例失败即阻断。
- 关键切片硬门槛：HIGH/CRITICAL/security 等切片准确率不得低于 0.80。
- 证据检查：指纹不一致、重复运行不稳定、人工复核占比过高、逐例 PASS→FAIL 回归均阻断。

### 11.4 端到端实测（demo 规则引擎）

- 评测集：`contract-callback-qc/v4-prod`，16 例全部审批，指纹 `f1cb49c5c12e61a09c0c36bb8cca49c3705082798b0e268fd3c2dce794dfe371`。
- 基线 `eval-7048c8560c7946fb`：accuracy=1.000，pass@3=1.000，consistency=1.000。
- 坏规则候选 `eval-701575afbc5b4f58`：accuracy=0.5625，7 例失败。
- 门禁：阻断，20 条违规，含关键样本失败、`riskLevel:HIGH` 切片 0.167、逐例回归。
- 等价候选 `eval-28fa0f62a5ec42c2`：门禁通过，0 违规。
- 覆盖保护：尝试覆盖已审批评测集返回 HTTP 400 + 指纹差异提示。

### 11.5 与投产目标仍有距离

已补齐：数据集元数据/不可变性、四层观测、分层门禁、逐例回归、重复运行稳定性、环境快照。
仍需：经过人工校准的 LLM judge、标注持久化与一致性系数、线上 trace 采样回流、评测产物多租户隔离与 RLS、统计置信区间、独立验证审批工作流、高风险变更的委员会签核。

## 12. 对照式质检判定管线（阶段 0–4 已落地）

依据 `DIAGNOSIS_DRIVEN_REDESIGN.md` 分阶段实现，详见 `PIPELINE_IMPLEMENTATION.md`。

- **数据契约**：`case/case-bundle.json`（13 题话术模板 + 28 系统字段 + 口径冲突 + 数据缺口 + 脱敏白名单），`CaseBindingGate` fail-closed，绝不跨单比对。
- **判定单元**：`QuestionUnit`（题号/渲染后标准话术/坐席实际话术/应答序列/解释再确认动作/证据行号），替代文本行。
- **三层判定**：L4a 确定性门禁（`QcRuleEngine.gate`）、L4b 系统数据核对、L4c 语义对齐（默认离线词库基线，可选 `@Primary` 真实 LLM），25 条规则的 `judgeMode/requiredData/llmAllowed` 见 `rules/rule-judge-metadata.json`。
- **门禁与演练**：`PipelineEvalGate` 按规则/层切片；`/api/qc/drill/run` 做抽样复核 → 门禁 → 灰度 → 转正 → 回滚演练。
- **主要接口**：`/api/qc/pipeline/inspect`、`/api/qc/pipeline/metadata`、`/api/qc/diagnostics`、`/api/qc/compare`、`/api/qc/case-bundle`、`/api/qc/eval/regression`；管理页「诊断管线」页签可操作。
- **兼容**：旧 `/api/qc/inspect` 与评测集 `contract-callback-qc` 行为不变，新管线独立灰度。
