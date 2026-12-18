# 自建案例质检与 P0 修复（多案例 bundle 透传）

## 1. 本次交付

| 项 | 内容 |
|---|---|
| P0 修复 | 选中的 `CaseBundle` 透传到 L3 题目对齐、L4b 系统数据核对、诊断探针；结果指纹改用本次案例包 |
| 特征 1 | 页面「自建案例质检」页签：转写文本 + 保单/客户信息 + 标准话术三输入，直接质检 |
| 特征 2 | 对外接口：`POST /api/qc/adhoc/inspect`（快速验证）、`POST /api/qc/adhoc/normalize`（解析预览）、`GET /api/qc/adhoc/example`（示例）、`GET /api/qc/adhoc/policies`；主接口 `POST /api/qc/inspect` 支持 `caseData` + `bindingPolicy` |
| 新增 | `StandardQcResultAssembler`：标准化结果 `qc-result/1.0`，含逐规则状态 |
| 测试 | `AdHocCaseQcTest` 10 例；全量 51 例通过 |

## 2. P0 缺陷与修复

**缺陷**：多案例只接了一半。`CaseBindingGate` 用注册表选中的案例包，但 `L4bSystemDataChecker`（`check()` 内 `loader.get()`）与 `QuestionUnitBuilder`（`build()` 内 `loader.get()`）仍写死内置案例，`EngineInspector` 同样。后果：放入新案例包后绑定能通过，但**系统数据核对与题目对齐仍用另一单数据**，结论会静默出错。

**修复**：

| 文件 | 改动 |
|---|---|
| `QuestionUnitBuilder` | 新增 `build(transcript, diagnostics, CaseBundle)`；旧签名委托内置案例（兼容） |
| `L4bSystemDataChecker` | 新增 `check(transcript, units, CaseBundle)`；旧签名委托内置案例 |
| `EngineInspector` | 新增 `inspect(n, rawTranscript, CaseBundle)`，绑定结果/权威基准/缺口登记跟随本次案例包 |
| `QcPipeline` | 新增 `RunOptions(mode, caseId, bundle, bindingPolicy)`；三层组件统一使用本次案例包；`bundleFingerprint` 改用本次案例包；未知 `caseId` 抛 `IllegalArgumentException`（接口层返回 400） |
| `BindingResult` | 新增 `CALLER_ASSERTED` 决策与 `verified()`（仅 `ACCEPT` 视为机器校验通过） |

**回归证据**（`AdHocCaseQcTest`）：

- `l4bUsesProvidedBundleNotBuiltin`：同一录音用内置案例包会命中 R16/R22 产品名不一致，用自建案例包不命中。
- `questionUnitsUseProvidedBundle`：题 1 标准话术来自自建案例；自建只给 5 题时不再出现内置案例的第 13 题。

## 3. 绑定策略（bindingPolicy）

| 策略 | 行为 | verdict 上限 |
|---|---|---|
| `ENFORCE`（默认） | 绑定不通过：STRICT → `CASE_MISMATCH` 拒绝判定；DIAGNOSTIC → 只跑 L4a 红线，其余转人工 | 可 PASS（须绑定 `ACCEPT`） |
| `LENIENT` | 绑定不通过仍做 L4a/L4b/L4c 全层判定 | **禁止 PASS**（无违规时为 `MANUAL_REVIEW`） |
| `SKIP` | 调用方断言同案例，不做机器校验；`binding.decision=CALLER_ASSERTED` | **禁止 PASS**；`resultGrade=NON_COMPLIANCE` |

口径纪律：未校验 ≠ 已通过。任何未通过机器绑定校验的结果，`resultGrade` 均为 `NON_COMPLIANCE`。

## 4. 自建案例输入（AdHocCaseInput）

```json
{
  "caseId": "ADHOC-DEMO-001",
  "version": "adhoc-1",
  "policyText": "客户标识：尹爱华女士\n投保日期：2026年10月31日\n险种名称：前海智慧优选2026A养老年金保险分红型\n回访工号：691\n回执签收日：2026-11-05",
  "policyData": { "险种名称": "…" },
  "scriptText": "1｜确认本人｜您好，请问您是尹爱华女士吗？\n2｜确认投保信息｜…",
  "standardQuestions": [ { "no": 1, "name": "确认本人", "script": "…", "checked": "是" } ],
  "bindingKeys": {}, "templateValues": {}, "maskWhitelist": [], "dataGaps": [], "conflictNotes": []
}
```

- 保单文本：每行 `字段：值`，分隔符支持 `： : = | ｜ 制表符`；`#`/`//` 开头为注释；表头行（字段｜值）自动跳过。
- 话术文本：每行一题，`题号｜题目名称｜标准话术｜勾选状态`（也支持 `题号：话术`、`题号. 话术`）。
- 结构化参数与文本同时给出时，**结构化优先**。
- 自动派生：`bindingKeys`（10 个绑定键按字段名候选表）、`templateValues`、`maskWhitelist`（含 `*`、`（空）`、`XX` 等脱敏值）、`dataGaps`（L4b 所需但未提供的字段）、`caseId`（缺省 `ADHOC-<hash8>`）。
- 自建案例**不做占位符抽取**：模板即逐字话术，渲染结果必然与 verbatim 一致。
- 校验：保单信息或标准话术为空 → `400`，不静默降级。

**结构化 JSON 字段说明**（页面「输入形态 → 结构化 JSON」与接口 `caseData` 完全一致）：

| 字段 | 类型 | 说明 |
|---|---|---|
| `policyData` | `Map<String,String>` | 保单/客户字段；值为标量，JSON 数字/布尔会自动转字符串；**不支持嵌套对象/数组** |
| `standardQuestions` | `List<{no,name,script/verbatim,checked,abnormal,options}>` | 标准话术 + 每题勾选结果 |
| `checkedResults` | `Map<String,String>` | 独立勾选结果（键支持 `8`/`第8题`），**覆盖**题目内 `checked`；用于问卷结果单独成表 |
| `bindingKeys` / `templateValues` / `maskWhitelist` / `dataGaps` / `conflictNotes` | 同文本模式派生字段 | 显式给出则优先，不给出则按字段名派生 |

结论：**不是只能传 text**。`policyText`/`scriptText` 只是 Excel 粘贴的便捷形态；`policyData`/`standardQuestions`/`checkedResults` 是等价的结构化 JSON 形态，结构化优先。回访转写文本仍单独放 `transcript`。

## 4.1 原始案例预设（一键载入）

最初提供的四类原始输入实际属于**两个不同案例**，原始材料已明确标注"请勿混用"，因此做成三个预设而不是硬拼成一个：

| id | 内容 | 用途 |
|---|---|---|
| `ORIGINAL-2015` | 2015 保单/客户信息（**Excel 原字段 31 项**）+ 13 题标准话术（**7 个原列名**）+ 勾选结果（第 8/9 题已勾选）；无同案例录音 | 解析预览；补全同单录音后可质检 |
| `ORIGINAL-2026-YINAIHUA` | 尹爱华原始回访转写 + 录音中可观测的 6 个保单字段 + 按录音逐题还原的 13 题话术（勾选未知） | 端到端质检；不臆造保费/回执签收日 |
| `ORIGINAL-MIXED-DEMO` | 四类原始输入一次性混用 | **反例**：验证 STRICT+ENFORCE 下必须 `CASE_MISMATCH`，禁止 PASS |

预设文件在 `src/main/resources/case/presets/`，通过 `transcriptRef`/`caseDataRef` 引用原始材料，避免复制漂移。2015 案例的 `caseDataRef` 指向 `case/presets/sources/ORIGINAL-2015-EXACT.json`，按两份 Excel **原字段/原列名**保存：

- `policySheets`：`客户与保单信息`（`分类｜字段｜值`）、`险种信息`（`字段｜值`）、`交叉提示`（`序号｜提示`）三张长表原样保留；
- `policyData`：31 个原字段，含 `序号`、`缴费年限或年龄`、`保障年限或年龄`、`保费`（不改写为 `险种保费`）；
- `scriptSheets[0].columns`：`题号｜题目名称｜异常答案标记｜标准话术（逐字）｜选项｜截图勾选状态｜截图来源`；每题 `sourceRow` 保留这些原列名与原值（异常标记为「是」/空，勾选状态为「未勾选」/「是（已勾选）」）。

`AdHocPresetService` 遇到带 `policyData`+`standardQuestions` 的引用源时原样透传，不再做归一化映射。

- `GET /api/qc/adhoc/presets` → 预设列表（id/title/note/expected）
- `GET /api/qc/adhoc/presets/{id}` → `{id,title,note,expected,transcript,caseData}`

## 5. 标准化结果（qc-result/1.0）

关键字段：

```
schemaVersion, generatedAt, verdict, riskLevel, deduction, reason, judged,
mode(STRICT|DIAGNOSTIC), bindingPolicy, bindingVerified, resultGrade(COMPLIANCE|NON_COMPLIANCE),
boundCaseId, bundleFingerprint, semanticAligner, llmBacked,
binding{decision, accepted, verified, matched, mismatches, unobservable, whitelisted, manualConflicts},
counts{violations, manual, passed, notEvaluated, rules},
violations[{ruleId, layer, judgeMode, basis, lineNos, systemValue, actualValue, deduction}],
manualItems[{ruleId, layer, judgeMode, reason}],
ruleResults[25 条：ruleId, layer, judgeMode, llmAllowed, status, confidence, basis, reason, lineNos, systemValue, actualValue, requiredData],
questionUnits[], dataGaps[], qualityConflicts[], gate, diffs, warnings
```

逐规则 `status` 口径：

| status | 含义 |
|---|---|
| `VIOLATION` | 有可验证违规证据（带行号或系统值） |
| `MANUAL` | 转人工（权威数据缺失/未接入比对器） |
| `PASSED` | 该层本次已运行且未产出违规证据；L4a `confidence=DETERMINISTIC`，L4b/L4c 为 `BASELINE` |
| `NOT_EVALUATED` | 该层本次未运行（绑定被拒 / 诊断模式只跑 L4a） |

## 6. 接口

| 接口 | 说明 |
|---|---|
| `POST /api/qc/adhoc/inspect` | 快速验证：不经治理管线（无 HITL/审计），返回标准化结果；`usage` 字段明确标注 |
| `POST /api/qc/adhoc/normalize` | 只解析不判定：返回派生案例包、绑定键、题目、缺口、解析告警 |
| `GET /api/qc/adhoc/example` | 示例请求体 |
| `GET /api/qc/adhoc/policies` | 绑定策略说明 |
| `GET /api/qc/adhoc/presets` | 原始案例预设列表 |
| `GET /api/qc/adhoc/presets/{id}` | 单个预设全文（transcript + 结构化 caseData） |
| `POST /api/qc/inspect` | 正式入口：新增 `caseData` + `bindingPolicy`；响应新增 `standard` 与 `warnings`；未知 `caseId`/非法 `caseData` 返回 400 |

## 7. 端到端实测（服务 18210）

以尹爱华真实录音 + 该单保单信息与 13 题标准话术（自建案例）：

| 场景 | 结果 |
|---|---|
| `normalize` | 13 题 / 10 字段 / 绑定键 7 项 / 缺口 21 项 / 0 告警 |
| `adhoc/inspect` ENFORCE | `MANUAL_REVIEW`、0 扣分、绑定 `ACCEPT`（4 项一致：客户标识/投保日期/险种/工号）、`verified=true`、`resultGrade=COMPLIANCE`、逐规则 18 PASSED + 7 MANUAL、题目单元 15 |
| 注入 R23 红线 | `FAIL`、扣 30、证据行号 38 |
| `adhoc/inspect` SKIP | `CALLER_ASSERTED`、`NON_COMPLIANCE`、不返回 PASS |
| 主接口 + `caseData` | `NEW_PIPELINE`、`standard` 26 字段、`COMPLIANCE` |
| 回归（无 caseData） | STRICT → `CASE_MISMATCH`；DIAGNOSTIC → `MANUAL_REVIEW`（行为不变） |
| 错误入参 | 未知 `caseId` → 400；空 `caseData` → 400 |

## 8. 遗留与边界

1. 自建案例要拿到 `PASS`，需绑定字段在录音中可观测（客户标识/工号/投保日期/险种至少 2 项一致）；仅粘贴无元信息头的文本时事实抽取有限，可能落入 `INSUFFICIENT_EVIDENCE` → 用 `LENIENT`/`SKIP` 可继续判定但不会给 PASS。
2. `fact` 抽取仍只覆盖 `customerMarker/agentNo/applicationDate/productName/salesPerson`；`salesChannel/serviceHotline/insuredName/agentName/idTail/receiptDate` 目前恒为不可观测（不参与比对），如需提高绑定强度要扩展 L1 抽取。
3. 自建案例不落库、不进案例注册表；需要长期复用的案例仍应整理为 `case/bundles/*.json`。
4. `/api/qc/adhoc/*` 不经治理管线，不得作为正式合规结论通道。

## 9. 原始案例预设实测（服务 18210，17:14 构建，按 Excel 原字段修正后）

| 场景 | 结果 |
|---|---|
| `GET /presets` | 3 个预设；2015 无转写文本，另两个有转写文本 |
| `ORIGINAL-2015` normalize | 13 题 / **31 原字段** / 10 绑定键 / 0 告警；第 8、9 题勾选值保留为「是（已勾选）」；无 `险种保费` 改写字段 |
| `ORIGINAL-2026-YINAIHUA` inspect（STRICT+ENFORCE） | `MANUAL_REVIEW`、0 违规、8 人工 / 17 通过、绑定 `ACCEPT` 且 `verified=true`、`resultGrade=COMPLIANCE` |
| `ORIGINAL-MIXED-DEMO` inspect（STRICT+ENFORCE） | `CASE_MISMATCH`、`judged=false`；不一致项含客户标识、投保日期、险种名称 |
| JSON 直传（含数字 `投保人年龄:59`、独立 `checkedResults`） | 年龄转字符串 `59`、题 1 勾选被覆盖为「是（已勾选）」、0 告警 |
| 全量测试 | `mvn clean test`：56 例通过，0 失败（新增 `AdHocPresetCaseTest` 5 例） |

## 10. 识别过程核实接口（不产出质检结论）

与质检接口的根本区别：**永不产出 `verdict`**。只回答「引擎看到的是否正确」。
判定被门禁拒绝时，核实报告照常产出。详见 `VERIFICATION_ENGINEERING.md`。

| 接口 | 说明 |
|---|---|
| `POST /api/qc/verify` | body：`{transcript, caseData?, caseId?, includeMutations?}`；`caseData` 与本文件 §4 完全一致（文本或结构化 JSON 均可） |
| `GET /api/qc/verify/classes` | 缺陷分类、严重度口径、未覆盖含糊信号、控制变量算子清单 |
| `POST /api/qc/verify/regression` | 把本次核实的缺陷固化为回归评测集并落库 |

响应：`schemaVersion / usage / boundCase / report / mutations[] / defectGate / regressionPreview[] / evidenceLines`。

| 场景 | 结果 |
|---|---|
| `ORIGINAL-2026-YINAIHUA` verify | 23 条缺陷 / 0 条阻断级 / 最高 `WARN`；识别完整；8/8 控制变量算子通过；门禁 `passed=true`；13 条回归用例 |
| `ORIGINAL-MIXED-DEMO` verify | 48 条缺陷 / 4 条阻断级（1 条 `BINDING_REJECTED` + 3 条 `BINDING_FIELD_MISMATCH`）/ 最高 `BLOCKER`；判定被拒仍产出完整报告 |
| 无 `caseData` | `boundCase.source=FALLBACK_BUILTIN`，不冒充同案例 |
| 响应含 `verdict` | 否（`report` 与顶层均无） |
| `POST /verify/regression` | 落库 `verification-regression/v2`，13 例，指纹 `61f30977…` |
| 全量测试 | `mvn clean test`：68 例通过，0 失败（`VerificationProbeTest` 12 例） |
| 识别过程显式化 | `report.trace[]` 每步含 `how`（如何识别）/ `guarantee`（正确性保证）；`GET /api/qc/verify/classes` 的 `steps` 同口径；控制变量追加 `3.<算子>` 行同样带 `how/guarantee` |
| 逐步自证账本 | `report.recognitionSteps[]` 每步含 `question / authority / inputs / method / checkpoints / conclusion / guarantees / falsifier / llmRole=NONE / selfContained / status`；`report.recognitionGuarantee` 给出自证统计与 6 类保证分布。2026 预设实测 14 步全部自证；混用反例同样 14 步全部自证（绑定 `CASE_MISMATCH` 仍产出完整账本） |
| 人话摘要 | `report.humanSummary`：`headline`（一句话结论）/ `trust`（可采信 / 暂不可采信）/ `tone`（ok/warn/no）/ `explain` / `attention[]`（需人工留意的 WARN 类，中文标题 + 人话说明 + 行号）/ `confirmed[]`（已人工确认口径）/ `stats`；仍不含 verdict |
| 全量测试 | `mvn test`：70 例通过，0 失败（`VerificationProbeTest` 14 例，含人话摘要与口径一致性断言） |

## 11. 用例级明细与摘要适用范围（2026-12-18）

| 项 | 内容 |
|---|---|
| `report.recognitionSteps[].caseEvidence[]` | 每步携带当前用例的真实执行产物表：`title / note / columns / rows`；六步分别给出逐句解析、分类逐条、控制变量对照、逐句对齐与题目单元、规则责任与缺口、绑定键逐键对照。统计数字不再是唯一可见内容 |
| `report.humanSummary.blockingReasons[]` | 不可采信时首屏列出阻断原因（人话标题 + 说明 + 行号），不再让人翻「已确认口径」 |
| `report.humanSummary.trustScope` | 明示 `trust` 只覆盖识别过程，不含合规/违规结论；`headline` 同步带「（仅评机器有没有看对，不代表这单合规或违规）」 |
| 步骤 `displayConclusion` | 未通过步骤自动带「原因：…」（缺陷人话说明或未通过核对点的期望/实测），不再只写「详见缺陷清单」 |
| 页面 | 每步展开后显示用例明细表（第一张默认展开、限高可滚动），行号点击跳回①转写文本对应行 |
| 全量测试 | `mvn clean test`：72 例通过，0 失败（新增用例明细与摘要适用范围断言 2 例） |
