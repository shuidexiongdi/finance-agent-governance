# 灰度验收闭环记录

> 验收日期：2026-12-18
> 代码基线：`3c539ae`（main，工作区干净）
> 运行环境：18210/18211，demo 模式（H2 内存），归档根 `/tmp/qc-audit-archive-18210-r8`
> 身份头：`X-Tenant-Id: demo-tenant`、`X-User-Id: qc-verifier`、`X-Roles: ADMIN`、`X-Channel: qc-desktop`
> 结论：**缺陷门禁放行 → 回归固化 → 灰度/转正/回滚 → 主接口同案例/跨单复测 全链路通过**。正式 STRICT 投产签字仍待待办 #129/#132 材料。

## 1. 验收链路与结果

| 步骤 | 操作 | 关键结果 |
|---|---|---|
| 1 核实识别过程 | `POST /api/qc/verify`，2026 预设（`ORIGINAL-2026-YINAIHUA`）+ `includeMutations=true` | 缺陷门禁 `passed=true`、`blocking=0`、最高 `WARN`、`identificationComplete=true`；23 条缺陷（12 INFO + 11 WARN）；响应无 `verdict`/`riskLevel` |
| 2 回归集固化 | `POST /api/qc/verify/regression`，同输入，`version=v2` | `verification-regression/v2`，13 例，`APPROVED`，指纹 `61f30977956f27b689650760b73a0240257a3dc949bdbb82a1d10720c6eb93ea` |
| 3 灰度推演 | `GET /api/qc/drill/run` | 3 个抽样样本全部 `passed`，`accuracy=1.0`，`gatePassed=true`，`skillVersionBefore=v1`，`rollout.decision=DRY_RUN_OK` |
| 4 灰度演练 | `POST /api/qc/drill/run?apply=true` | `v1 → GRAY v2 → ACTIVE v2 → rollback v1`，`restored=true`，`decision=ROLLBACK_VERIFIED`；演练后再次推演仍为 `v1 / DRY_RUN_OK` |
| 5 主接口同案例 | `POST /api/qc/inspect`，2026 预设，`STRICT + ENFORCE + caseData` | `NEW_PIPELINE`、`MANUAL_REVIEW`、`COMPLIANCE`、绑定 `ACCEPT`（`verified=true`，4 字段一致：客户标识/投保日期/险种/工号）、`judged=true`、0 违规 / 17 通过 / 8 人工 |
| 6 主接口跨单反例 | `POST /api/qc/inspect`，`ORIGINAL-MIXED-DEMO`，`STRICT + ENFORCE + caseData` | `NEW_PIPELINE`、`CASE_MISMATCH`、`NON_COMPLIANCE`、`bindingVerified=false`、`judged=false`、25 条未评估、0 判定 |

## 2. 缺陷门禁明细（步骤 1）

- 6 步识别 trace 完整，控制变量 8 个算子全部 `asExpected=true`（合计 trace 14 段）。
- 缺陷分类：元数据解析不正确 4、对话定位不准 9、案例绑定 2、语义理解不准确 8。
- 无阻断级（`BLOCKER`/`ERROR`）缺陷；`PipelineEvalGate.evaluateDefects` 放行。
- 回归预览 13 条，`expectedVerdict` 固定 `MANUAL_REVIEW`，标签来自权威基准。

## 3. 阶段 4 灰度演练明细（步骤 3–4）

抽样复核（`accuracy=1.0`）：

| 样本 | 期望 | 实际 | passed | gatePassed | 扣分 | 人工项 | 绑定决策 |
|---|---|---|---|---|---|---|---|
| real-transcript（跨单真实录音） | CASE_MISMATCH | CASE_MISMATCH | true | true | 0 | 0 | CASE_MISMATCH |
| same-case-compliant（同案例合规） | MANUAL_REVIEW | MANUAL_REVIEW | true | true | 0 | 9 | ACCEPT |
| same-case-violation（同案例违规 R23） | FAIL | FAIL | true | true | 30 | 9 | ACCEPT；违规 R23 |

回滚验证（`rollout`）：`before=v1`、`grayVersion=v2`（GRAY）、`promotedVersion=v2`（ACTIVE）、`rollbackVersion=v1`、`versionAfter=v1`、`restored=true`、`decision=ROLLBACK_VERIFIED`。

演练回归集：`diagnosis-regression/drill-7f229bf9`，8 例，指纹 `5199991829bf5b9cdaee50d48e2add0acbab52185ab98d94d37ae3c215c1fa4b`。

## 4. 主接口复测明细（步骤 5–6）

| 维度 | 同案例 2026 预设 | 跨单 MIXED 反例 |
|---|---|---|
| verdict / engineMode | `MANUAL_REVIEW` / `NEW_PIPELINE` | `CASE_MISMATCH` / `NEW_PIPELINE` |
| resultGrade / judged | `COMPLIANCE` / `true` | `NON_COMPLIANCE` / `false` |
| binding | `ACCEPT`、`verified=true`、无 mismatch | `CASE_MISMATCH`、`verified=false`、3 项 mismatch（客户标识/投保日期/产品） |
| 逐规则计数 | 25 条：17 通过 / 0 违规 / 8 人工 / 0 未评估 | 25 条未评估（拒绝判定） |
| 违规 / 扣分 | 无 / 0 | 无 / 0 |
| approvalId | 无（无自动违规） | 无（拒绝判定） |
| semanticAligner / llmBacked | `OFFLINE_LEXICON` / `false` | `N/A` / `false` |

主接口与 `POST /api/qc/adhoc/inspect` 对同一输入给出完全一致的标准化结论（`MANUAL_REVIEW`、`COMPLIANCE`、17/0/8）。

## 5. 结论

1. 修复 5 条阻断缺陷后，`ORIGINAL-2026-YINAIHUA` 仍通过缺陷门禁，回归集 v2 重新落库成功。
2. 阶段 4 灰度演练在修复后重新执行通过：抽样准确率 1.0，`GRAY → promote → rollback` 完整走通并恢复 `v1`。
3. 主接口保持 design 口径：同案例缺权威数据时 `MANUAL_REVIEW`（不冒充 PASS），跨单 fail-closed 为 `CASE_MISMATCH`。
4. 灰度验收闭环成立；本次验收**不等同于正式 STRICT 投产签字**。

## 6. 边界与遗留

1. `ORIGINAL-2026-YINAIHUA` 是自建预设（仅 6 个录音可观测保单字段 + 按录音还原的 13 题话术，勾选未知）；`case/bundles/` 仍为空，正式权威案例包需待办 #129/#132 补材料。
2. 阶段 4 演练仍使用内置 2015 案例包与 3 个固定样本；与 2026 的核实/回归集 v2（13 例）是两套验收集。本轮为串联验收，`evaluateDefects` 与 `verification-regression` 尚未成为 drill 的硬放行条件（后续工程化加固项）。
3. 本次运行在 demo 模式（H2 内存），重启后内存中的回归集丢失，需重新执行步骤 2；本次已重新落库。
4. 同案例无自动违规、跨单拒绝判定，均未触发 HITL 审批；HITL 链路的违规场景复测不在本轮范围。

## 7. 复现命令

```bash
# 1) 取预设
curl -s -H 'X-Tenant-Id: demo-tenant' -H 'X-User-Id: qc-verifier' -H 'X-Roles: ADMIN' \
  http://127.0.0.1:18210/api/qc/adhoc/presets/ORIGINAL-2026-YINAIHUA > /tmp/qc_preset_2026.json

# 2) 核实 + 回归固化（body 为 {"transcript": <preset.transcript>, "caseData": <preset.caseData>, "includeMutations": true}）
#    详见 VERIFICATION_ENGINEERING.md §5

# 3) 灰度推演 / 演练
curl -s -H 'X-Tenant-Id: demo-tenant' -H 'X-User-Id: qc-verifier' -H 'X-Roles: ADMIN' \
  http://127.0.0.1:18210/api/qc/drill/run
curl -s -X POST -H 'X-Tenant-Id: demo-tenant' -H 'X-User-Id: qc-verifier' -H 'X-Roles: ADMIN' \
  'http://127.0.0.1:18210/api/qc/drill/run?apply=true'

# 4) 主接口复测
#    body: {"transcript":..., "caseData":..., "mode":"STRICT", "bindingPolicy":"ENFORCE"}
#    POST http://127.0.0.1:18210/api/qc/inspect
```
