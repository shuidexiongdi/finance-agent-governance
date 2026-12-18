# 主接口切换到新判定管线：启动与实测报告

> 日期：2026-12-16
> 对应建议：此前 4 条建议中的第 3 条「把 `/api/qc/inspect` 切到新管线，旧词表引擎降级为回退分支」。
> 结论：**已落地并启动，可直接看效果**；其余 3 条已登记待办，按材料/业务确认情况推进。

## 1. 结论

- `/api/qc/inspect` 主路径已切到 `QcPipeline`（L1 规范化 → L2 案例绑定 → L3 题目单元 → L4a/b/c → L5 诊断门禁）。
- 旧词表 `QcRuleEngine` 仅在**新管线抛异常**或**评测跑批**时运行，成为回退/兼容分支。
- 治理链未拆：RBAC/输入安全/审计/HITL/token 观测仍由 `AgentInvocationPipeline` 承载；FAIL 仍自动挂起合规审批。
- 实测三类样本行为符合预期，且既有 16 例评测仍为 16/16（accuracy=1.0）。

## 2. 归因

此前新管线只有独立入口 `/api/qc/pipeline/inspect`，页面与业务调用仍走旧引擎，因此「题目级判定、案例绑定 fail-closed、人工缺口不冒充满足规则」这些修复对用户不可见。切换点放在 `QcService.executeInspection()`：非评测请求优先调用 `primaryPipeline.run()`，把 `PipelineOutcome` 映射回兼容的 `QcResult`，并附 `engineMode` 与 `pipeline` 证据快照。

切换中发现并修复一个真实缺陷：`PipelineOutcome` 的门禁字段是 `gateResult()`，最初误写为 `gate()`；增量编译未暴露，服务运行时才以 `Unresolved compilation problems` 失败。已改为 `gateResult()` 并执行 `mvn clean test`，避免假通过。

## 3. 建议（待办状态）

| # | 建议 | 状态 | 下一步 |
|---|---|---|---|
| 1 | 同案例真实录音重跑阶段 4 演练 | 待办（阻塞） | 需你补充与两份表同一保单号的真实录音 |
| 2 | L4c 独立黄金集 + 单独门禁 | 待办 | 业务标注正例/反例/边界例后再开启真实 LLM |
| 3 | 主接口切换 + 旧引擎回退 | **已完成并启动** | 本轮交付 |
| 4 | 业务确认 5 项口径冲突 + 补 10 项系统字段 | 待办 | 需业务/系统接口提供，不用 LLM 补全 |



## 4. 详情

### 4.1 实测结果（服务 18210 / 18211，带 bank-a/admin/ADMIN 身份头）

| 样本 | verdict | engine | 扣分 | 案例绑定 | 题目单元 | 违规事实 | 人工项 | HITL |
|---|---|---|---|---|---|---|---|---|
| 同案例合规 | `MANUAL_REVIEW` | NEW_PIPELINE | 0 | ACCEPT | 14 | 无 | 9 | 否 |
| 同案例违规（R09+R23） | `FAIL` | NEW_PIPELINE | 60（按事实去重，2 个事实） | ACCEPT | 13 | R09 / R23 | 9 | **是**，已挂 approvalId |
| 非同案例真实录音 | `CASE_MISMATCH` | NEW_PIPELINE | 0 | CASE_MISMATCH（3 字段不一致） | 18 | 无 | 0 | 否（fail-closed 拒绝判定） |

同案例合规返回 `MANUAL_REVIEW` 而非 `PASS` 是**刻意设计**：9 项权威数据缺口（问卷勾选、换证编码、保单类型等）转人工确认，不计入自动违规，也不冒充「满足规则」。

### 4.2 评测兼容性

- `mvn clean test` 全量通过。
- `/admin/api/eval/run`（`contract-callback-qc/v1`）实测 `metrics.total=16, passed=16, accuracy=1.0`，说明评测跑批仍走旧引擎，历史口径未被切换影响。

### 4.3 主要改动

| 文件 | 改动 |
|---|---|
| `service/QcService.java` | 注入 `QcPipeline`；`executeInspection()` 主路径切新管线并映射结果；异常处理回退旧引擎；抽出 `finishInspection()` 保证两路径 HITL/审计/上下文一致；评测固定旧路径 |
| `model/QcResult.java` | 新增 `engineMode` 与 `pipeline` 证据快照字段 |
| `web/QcController.java` | 响应增加 `engineMode/pipeline`；新增 `/api/qc/samples/real` 供页面载入真实非同案例文本 |
| `resources/application.yml` | `qc.pipeline.main-enabled: true`，可一键切回旧引擎 |
| `static/index.html` | 按钮改为「同案例合规 / 同案例违规 / 非同案例真实文本」；结果页新增「新管线判定证据」区（绑定、题目单元、违规、人工项、门禁、指纹） |

### 4.4 启动与查看

```bash
cd contract-callback-qc
SERVER_PORT=18210 ADMIN_PORT=18211 mvn spring-boot:run
```

- 用户页面：<http://127.0.0.1:18210/index.html>
- 管理页面：<http://127.0.0.1:18211/admin.html>
- 身份头：`X-Tenant-Id: bank-a`、`X-User-Id: admin`、`X-Roles: ADMIN`
- 回退开关：启动时加 `--qc.pipeline.main-enabled=false`，主接口即恢复旧词表引擎。

### 4.5 遗留风险

1. 两份补充表与真实录音非同一案例，题目级对齐与 L4b 只在构造样本上验证；同案例真实录音到位前不能宣称真实数据准确率。
2. L4c 默认离线基线；真实 LLM 模式仍缺独立黄金集门禁，不建议直接开启。
3. 9 项人工缺口与 5 项口径冲突未消除，合规样本返回 `MANUAL_REVIEW` 是正确行为，不应被「调」成 PASS。
4. 审计冷归档日志出现 `FileAlreadyExistsException`（同一 session 多次请求写同名 segment），属归档器分片键问题，不影响本次判定，但应单独立项修复。
