# 对照式质检判定管线：分阶段落地结果

> 日期：2026-12-16
> 依据方案：`DIAGNOSIS_DRIVEN_REDESIGN.md` 第 6 节（阶段 0–4）
> 判定结论：**五个阶段全部落地并通过测试**，未改旧管线判定行为（旧评测 16/16 与 SkillsHub/AG-UI 逻辑保持兼容），新管线以独立入口提供。

---

## 0. 一句话结论

把「识别过程」工程化后，判定单元从**文本行**升级为**题目级 QuestionUnit**，判定依据从「词表命中」升级为「CaseBundle 权威数据 + 三层判定责任矩阵」，并把诊断能力固化为**发布门禁**。真实录音文本仍被 `CASE_MISMATCH` 正确拒绝（不与另一张单混用），同案例样本可判定、可追溯、可灰度。

## 1. 阶段 0 · 数据契约与案例绑定门禁（阻断性前置）

| 产物 | 文件 |
|---|---|
| 单案例权威数据包（13 题模板 + 28 系统字段 + 5 口径冲突 + 10 数据缺口 + 脱敏白名单） | `resources/case/case-bundle.json` |
| 契约对象 | `pipeline/CaseBundle.java`、`QuestionUnit.java`、`VerdictEvidence.java`、`Diagnostics.java`、`BindingResult.java`、`NormalizedTranscript.java` |
| 加载与指纹 | `CaseBundleLoader.java`（`fingerprint()`，实测 `7f229bf9ff89c596`） |
| L1 输入规范化 | `TranscriptNormalizer.java`：剥 `（N分N秒）`、滤文件头元信息、无角色行不再兜底为坐席、保留原始行号回指 |
| L2 fail-closed 绑定 | `CaseBindingGate.java`：关键字段不一致 → `CASE_MISMATCH`；可观测字段 <2 → `INSUFFICIENT_EVIDENCE`；脱敏/占位进白名单；口径冲突降级人工 |

实测：真实录音 3 个关键字段不一致（客户标识/日期/产品）→ 拒绝判定；同案例构造文本 3 字段一致 → `ACCEPT`，脱敏工号 `***` 白名单跳过。主体信息不再用正则猜（旧实现 `agentName=务人员` 类污染已消除）。

## 2. 阶段 1 · 可观测性与对照管线

| 产物 | 文件 |
|---|---|
| 常驻诊断探针（`Diagnostics` 一等产物） | `EngineInspector.java` |
| 双轨差异归因 + 回归用例建议 | `DiffAttributor.java` |
| 独立标注回归集（接 `EvalSet.fingerprint()`） | `RegressionCaseGenerator.java`（`diagnosis-regression`） |
| 接口 | `DiagnosticsController.java`：`POST /api/qc/diagnostics`、`GET /api/qc/case-bundle`、`POST /api/qc/compare`、`POST /api/qc/eval/regression` |
| 页面 | `admin.html` 新增「诊断管线」页签 |

`Diagnostics` 常驻输出：解析轮次与行号、应答分类、锚点命中位置、清洗前后控制变量、案例绑定结果、题目对齐结果、证据、差异归因、缺口登记。**期望标签来自独立标注**（`labeledBy=compliance-review`、`labelBasis` 写明业务口径），不再按引擎输出反推，正面回应「16/16 自证」问题。

## 3. 阶段 2 · 题目级判定单元

| 产物 | 文件 |
|---|---|
| 话术模板渲染（13 题、9 个随单占位符） | `QuestionTemplateRenderer.java` |
| 2-gram 题目对齐（阈值 0.35） | `QuestionAligner.java` |
| QuestionUnit 构建（应答序列 / 解释再确认动作 / 差异题登记） | `QuestionUnitBuilder.java` |
| `QcRuleEngine` 收缩为 L4a | `QcRuleEngine.gate(...)`；`inspect()` 保留兼容入口 |

实测：13 题模板渲染结果与材料逐字话术 100% 一致；9 个占位要素分布在题 1/2/3/8/11/13；真实文本坐席句对齐多数标准题，未对齐句登记为追问/差异题。L4a 修复了此前实测的 4 类缺陷：R10 收窄后合规话术不误伤、R11 同话题约束不再跨话题误关联、R23/R24 与禁用话术不双扣、违规事实按「行号+事实族」去重。

## 4. 阶段 3 · 三层判定与规则级门禁

判定责任矩阵 `resources/rules/rule-judge-metadata.json`（25 条，含 `layer/judgeMode/requiredData/llmAllowed/reason`）：

| 层 | 条数 | 规则 | 实现 |
|---|---|---|---|
| L4a 确定性门禁 | 8 | R04/R05/R09/R10/R11/R22/R23/R24 | `QcRuleEngine.gate()` |
| L4b 系统数据核对 | 10 | R01/R06/R07/R08/R12/R13/R14/R15/R16/R25 | `L4bSystemDataChecker.java` |
| L4c 语义对齐 | 6 | R02/R17/R18/R19/R20/R21 | `SemanticAligner` + `RuleBasedSemanticAligner`（默认离线）/ `LlmSemanticAligner`（可选真实 LLM） |
| 人工/补数据 | 1 | R03（换证编码） | 显式登记，不得 LLM 补全 |

- **L4b**：只依据 `CaseBundle` 权威值（险种名称、回执签收日、问卷话术基准）做确定性比对；缺数据/脱敏产出 `MANUAL` 证据（`actionable=false`），**单列为人工项，不计入「满足规则」**，修正此前 9 条 `passed=true` 的口径误导。
- **L4c**：LLM 从「结果融合层」移到「语义对齐层」；输入是标准话术 + QuestionUnit，输出只采信带**原始行号**的语义判定项；规则白名单、行号校验、缺证据丢弃共同防幻觉。`qc.semantic.llm.enabled=true` 时启用 `deepseek-flash` 真实实现（`@Primary`），默认离线可复现基线。
- **门禁**：`PipelineEvalGate` 按规则/判定层切片，硬约束「可采信证据必须可验证」「L4c 证据必须带行号」，并计算精确率/召回率。
- **主编排**：`QcPipeline.java`（L1→L2→L3→L4a/b/c→L5），`PipelineController.java`：`POST /api/qc/pipeline/inspect`、`GET /api/qc/pipeline/metadata`；生效规则集仍从 SkillsHub `resolve()` 取，复用灰度/回滚底座。
- **去重扣分**：R12/R17/R20 归为同一 `RESPONSE_CONFLICT` 事实族，实测违规样本只扣 30 分（此前 90 分）。

## 5. 阶段 4 · 灰度演练与验收

`RolloutDrillService.java` + `RolloutDrillController.java`（`GET /api/qc/drill/run` 推演、`POST /api/qc/drill/run?apply=true` 真实演练）：

1. 抽样复核 3 个固定样本（真实录音 / 同案例合规 / 同案例违规），期望标签独立标注；
2. 生成诊断回归集（带指纹）作为验收集；
3. 规则级门禁 + 抽样准确率 ≥0.8 才允许灰度；
4. `apply=true` 时真实走 `publish(GRAY) → promote → rollback`，并校验生效版本恢复；
5. 输出演练报告（样本逐例、门禁切片、灰度状态链、结论）。

## 6. 验证结果

- 全量 `mvn test` 通过：新增 5 个测试类共 **23 个用例**，覆盖阶段 0–4；旧测试（规则引擎、技能版本、tokenizer、归档）全部保持通过。
- 端到端实测（服务 18210/18211）：
  - `/api/qc/pipeline/inspect` 真实文本 → `CASE_MISMATCH`、`judged=false`、0 证据（fail-closed）；
  - 同案例合规 → `MANUAL_REVIEW`，9 项人工/数据缺口单列、0 违规、门禁通过；
  - 同案例违规（R23）→ `FAIL`、扣 30 分、1 个去重违规事实、证据带行号；
  - `/api/qc/drill/run` → 抽样准确率 1.0、门禁通过、推演不改变生效版本；`apply=true` → `ROLLBACK_VERIFIED` 且版本恢复。
- 真实文本由 `src/test/resources/transcripts/real_callback.txt` 与 `src/main/resources/case/samples/real_callback.txt` 固化，可重复复现。

## 7. 仍未解决（必须显式登记，不得用 LLM 补全）

1. 权威数据缺口 10 项：投保人姓名、证件类型、保单号、实际问卷作答、真实工号、录音ID、保单领取方式、换证编码、电子/纸质保单标识、第二张单话术。
2. 5 项口径冲突待业务确认（犹豫期 10/15 天、回执签收日早于生效日、年龄粒度、保费/保额、产品名称一致性）。
3. L4c 真实 LLM 模式尚未接独立黄金集门禁（默认离线基线可验收）；开启 `qc.semantic.llm.enabled=true` 前需业务标注黄金集并单独设门槛。
4. 两份补充表与真实录音**非同一案例**，本单尚无同案例的真实录音，题目级对齐与 L4b 只在构造样本上验证；拿到同案例录音后需重跑阶段 4 演练。
5. 旧管线（`/api/qc/inspect`、评测集 `contract-callback-qc`）仍是原词表判定，未切换到新管线；切换需按阶段 4 灰度流程执行。

## 8. 复现命令

```bash
cd contract-callback-qc
mvn test                                     # 全量 23+ 用例
SERVER_PORT=18210 ADMIN_PORT=18211 mvn spring-boot:run
curl -s -H 'Content-Type: application/json' -H 'X-Tenant-Id: bank-a' -H 'X-User-Id: admin' -H 'X-Roles: ADMIN' \
  -d '{"transcript":"...","baselineVerdict":"MANUAL_REVIEW"}' http://127.0.0.1:18210/api/qc/pipeline/inspect
curl -s http://127.0.0.1:18211/api/qc/drill/run
```

## 9. 灰度验收闭环复验（2026-12-18，基线 `3c539ae`）

修复 5 条阻断级识别缺陷后，按「核实 → 缺陷门禁放行 → 回归固化 → 灰度推演/演练 → 主接口同案例/跨单复测」重新走通阶段 4：

- `POST /api/qc/verify`（`ORIGINAL-2026-YINAIHUA`）：`defectGate.passed=true`、0 阻断、23 条缺陷（12 INFO + 11 WARN）、8/8 控制变量符合预期、响应无 `verdict`。
- `POST /api/qc/verify/regression`：`verification-regression/v2` 13 例 `APPROVED`，指纹 `61f30977…`。
- `GET /api/qc/drill/run` → `POST /api/qc/drill/run?apply=true`：准确率 1.0、`v1 → GRAY v2 → ACTIVE v2 → rollback v1`、`ROLLBACK_VERIFIED`。
- 主接口 `/api/qc/inspect`：2026 同案例 `MANUAL_REVIEW / COMPLIANCE`（17 通过 / 0 违规 / 8 人工）；MIXED 跨单 `CASE_MISMATCH / judged=false`。

完整记录见 `GRAY_ACCEPTANCE_REPORT.md`。正式 STRICT 投产签字仍待同案例权威案例包（待办 #129/#132）。
