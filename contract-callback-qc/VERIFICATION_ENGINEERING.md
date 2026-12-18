# 识别过程工程化（Verification Engineering）

> 把「我当初如何识别出工程缺陷」从人脑里的对照诊断，变成系统内可调用、可回放、可回归、可阻断的能力。

## 1. 为什么必须工程化

原方案 `DIAGNOSIS_DRIVEN_REDESIGN.md` 第 2 节写明了识别过程 6 步，§3.2 L5 明确要求
「诊断能力变成发布门禁，而不是一次性报告」。但落地时只完成了前 2 步（可观测），
把「识别过程」做成了「按识别结论重写一套更好的判定管线」。

区别点：

| 我识别时具备的能力 | 工程对应物 | 本次补齐前 | 本次补齐后 |
|---|---|---|---|
| ① 权威基准（规则原文 + 两份 Excel + 真实文本） | `CaseBundle` / `CaseBindingGate` | 只用于绑定与 L4b 判定，不用于反查「引擎看错」 | `DefectDetectionProbe` 以它为唯一权威基准反查 |
| ② 引擎内部状态可观测 | `EngineInspector` / `Diagnostics` | 只 dump 不判定 | 探针逐项判定并产出 finding |
| ③ 反事实/控制变量实验 | `cleaningComparison` | 退化为 raw/cleaned 两个 verdict | `ControlVariableLab` 8 个算子 + 自动归因 |
| ④ 责任矩阵（源码定位 + 规则原文反查） | `RuleJudgeMetadata` / `DiffAttributor` | 只做 verdict/规则命中级归因 | 每条 finding 带 `attribution` 层归属 |
| ⑤ 逐项对照产出可复现结论 | 缺 | 无 | `POST /api/qc/verify` |
| ⑥ 判定与核实分离 | 缺 | 绑定被拒即 `rejected`，不产出任何识别结论 | 核实与判定分离，被拒时照常产出报告 |

## 2. 识别过程 6 步与工程对应物

| 步 | 名称 | 工程实现 | 报告字段 |
|---|---|---|---|
| 1 | 输入契约与规范化 | `TranscriptNormalizer` | `trace[0]` |
| 2 | 复现引擎内部状态 | `EngineInspector` → `Diagnostics` | `trace[1]` |
| 3 | 控制变量对照 | `ControlVariableLab`（8 算子） | `trace[2]` + `trace[3.x]` + `mutations[]` |
| 4 | 交叉验证（题目对齐） | `QuestionAligner` / `QuestionUnitBuilder` | `trace[3]` |
| 5 | 判定责任矩阵 | `RuleJudgeMetadata` | `trace[4]` |
| 6 | 权威基准反查 | `CaseBindingGate` + `CaseBundle` | `trace[5]` |

`identificationComplete = trace.size() >= 6`；不足 6 步时缺陷门禁直接阻断。

## 3. 缺陷分类与严重度

| 缺陷类 | 覆盖 | 归属层 |
|---|---|---|
| 案例绑定 | 跨单、期望值缺失、脱敏白名单、不可观测字段 | L1 事实抽取 ↔ L2 系统数据 |
| 对话定位不准 | 角色识别、时间戳剥离、题目对齐、题序、证据行号回指 | L1 规范化 / L3 题目对齐 |
| 元数据解析不正确 | 主体抽取、绑定期望值派生、模板渲染与逐字一致性、勾选与缺口登记 | L1 主体抽取 / L2 派生 / 权威基准 |
| 语义理解不准确 | 分类可复现性、词库缺口、组合口径、清洗敏感性 | 应答词库 / 语义分类层 |
| 解释和确认识别不准确 | 含糊 → 解释/再确认 → 明确应答 的多轮链归属 | L3 QuestionUnit 构建 |

严重度：`BLOCKER`（权威基准不可用或跨单）> `ERROR`（引擎看到的与基准不符）>
`WARN`（识别能力不足，需人工）> `INFO`（设计行为）。`BLOCKER`/`ERROR` 为阻断级。

每条 finding 的字段契约：

```
code / defectClass / severity / blocking / lineNos[] /
expected（权威期望） / observed（引擎观测） / detail（说明） /
attribution（归属层） / regressionCase（回归用例建议）
```

**纪律：核实报告永不包含 `verdict` / `riskLevel`。** 判定与核实分离。

## 4. 控制变量算子

每个算子只改一个输入维度，其余保持不变；预期不成立即登记为缺陷。

| 算子 | 改什么 | 预期 | 不成立说明 |
|---|---|---|---|
| `STRIP_META` | 删除元信息行（原始行级删除） | 分类计数与对齐句数不变 | 输入噪声进入判定 |
| `STRIP_TIMESTAMP` | 删除时间戳（原始正则删除） | 全部指标与基线一致 | 时间戳被并入正文参与判定 |
| `DROP_ROLE_MARKERS` | 去掉角色标记 | 轮次降为 0 | 存在「非空行=坐席」兜底 |
| `SWAP_ROLES` | 坐席/客户互换 | 轮次互换且指标变化 | 判定对角色不敏感 |
| `RESPONSE_ALL_CLEAR` | 客户应答全替换为「知道」 | unknown=0 且 clear=客户句数 | 明确应答词库缺口 |
| `RESPONSE_ALL_VAGUE` | 客户应答全替换为「知道一部分」 | unknown=0 且 vague=客户句数 | 含糊应答词库缺口 |
| `REVERSE_TURNS` | 轮次顺序反转 | 检出题号逆序 | 题目归属对顺序不敏感 |
| `TRUNCATE_HALF` | 截断后半段 | 轮次减少且无异常 | 变异未生效 |

「词库未覆盖的含糊信号」不靠人工假设：候选词在构造时由 `ResponseClassifier` 现场判定，
只有分类结果不含 `VAGUE` 的词才进入 `uncoveredVagueSignals`。

## 5. 接口

| 接口 | 说明 |
|---|---|
| `POST /api/qc/verify` | 核实一次输入。body：`{transcript, caseData?, caseId?, includeMutations?}`；`caseData` 支持文本与结构化 JSON 两种形态 |
| `GET /api/qc/verify/classes` | 缺陷分类、严重度口径、未覆盖含糊信号、算子清单 |
| `POST /api/qc/verify/regression` | 把本次核实的缺陷固化为回归评测集并落库 |

权威基准解析顺序：`caseData`（自建）→ `caseId`（注册表，未注册返回 400）→
注册表最佳匹配 → 内置案例兜底（`boundCase.source` 标明来源）。

响应结构：

```
schemaVersion / usage / boundCase / report / mutations[] /
defectGate / regressionPreview[] / evidenceLines{行号→原文}
```

`evidenceLines` 把 finding 引用的行号映射回原始文本，页面据此回指原文。

## 6. 缺陷 → 回归用例 → 门禁闭环

- `RegressionCaseGenerator.fromFindings(report, transcript)`：每条带 `regressionCase` 的缺陷生成一条
  `EvalCase`，`metadata` 记录 `origin`（缺陷码）、`defectClass`、`severity`、`attribution`、
  `expected`、`observed`、`expectedFix`、`lineNos`、`labelBasis`。
- **标签纪律**：`expectedVerdict` 固定为 `MANUAL_REVIEW`，依据是「缺陷修复前不得给出 PASS」这一
  权威口径，**不来自引擎输出**。
- `PipelineEvalGate.evaluateDefects(report)`：识别过程不足 6 步、或存在未修复的
  `BLOCKER`/`ERROR` 缺陷，即 `passed=false` 并列出违规明细。与判定门禁（证据可采信性）分离。

## 7. 实测（服务 18210，2026-12-18 修复后构建）

| 场景 | 首轮基线（修复前） | 修复后 |
|---|---|---|
| `ORIGINAL-2026-YINAIHUA`（真实录音 + 同单数据） | 38 条缺陷 / 5 条阻断级 / 最高 `ERROR`；门禁 `passed=false`；29 条回归用例 | 23 条缺陷 / 0 条阻断级 / 最高 `WARN`；识别完整；8/8 控制变量算子符合预期；门禁 `passed=true`；13 条回归用例 |
| `ORIGINAL-MIXED-DEMO`（四类原始输入混用） | 61 条缺陷 / 9 条阻断级 / 最高 `BLOCKER` | 48 条缺陷 / 4 条阻断级（1 条 `BINDING_REJECTED` + 3 条 `BINDING_FIELD_MISMATCH`）/ 最高 `BLOCKER`；**判定被拒仍产出完整核实报告** |
| 无 `caseData` | `source=FALLBACK_BUILTIN`，不冒充同案例 | 同左 |
| `POST /api/qc/verify/regression` | 落库 `verification-regression/v1`，29 例 | 落库 `verification-regression/v2`，13 例，指纹 `61f30977…` |
| 响应含 `verdict` | 否（报告与顶层均无） | 同左 |

本轮修复的 5 条阻断级缺陷（探针检出 → 根因修复 → 回归固化）：

| 缺陷码 | 根因 | 修复 | 修复后观测 |
|---|---|---|---|
| `VAGUE_SIGNAL_UNCOVERED` / `D3-LEXICON-VAGUE` | 词库 VAGUE.type2 无「一部分」类表达；`ResponseClassifier` 只做整句相等/包含，口语变体落空 | 词库补「一部分」；分类器增加口语核心匹配（去句首语气词 嗯/啊/哦… 与句尾 吧/啊/呀… 后再匹配，≤2 字仍要求与整句或核心相等） | 「嗯，知道一部分」判 `VAGUE`；`RESPONSE_ALL_VAGUE` 变异 unknown=0、vague=16/16；`D3-LEXICON-VAGUE` 降为 `INFO` |
| `HIGH_UNKNOWN_RATE` | 10/16 UNKNOWN，全是口语应答变体 | 同上（`嗯，是吧`/`嗯，是`/`嗯，知道` 等落入词库） | unknown=3/16，仅剩行 10「1968，1121」/ 行 12「11月」/ 行 36「谢谢」 |
| `REMEDIATION_CHAIN_TRUNCATED`（行 11 / 25） | `QuestionUnitBuilder` 遇下一个坐席句即 `break`，再确认后的应答被截断 | 下一坐席句若是其他标准题锚点则 `break`；若是同题/未对齐且命中再确认词表，登记 `RECONFIRM` 后 `continue` | 题3 单元应答 `[10, 12]` + 动作 11；题9 单元应答 `[24, 26]` + 动作 25 |
| `FACT_NOT_AUTHORITATIVE` / `SALESPERSON_CONFLICT` | `SALES_PERSON` 正则贪心，把「通过代理人购买了我公司的…」误抓为「购买了我」 | 正则加后边界（购买/处/的/…），非贪婪取 2–4 字姓名 | 抽取 `salesPerson=黄新武`，两条告警消失 |

附带收紧：`RECONFIRM_WITHOUT_VAGUE` 对拾音澄清（动作含「没有听清/没听清」）豁免，
不再把题3的澄清误报为跨题再确认；`QuestionUnitBuilder` 的锚点边界同时防止把下一题应答吞进上一题。

修复后真实录音剩余 `WARN`（非阻断，均属数据缺口或信息性回答，转人工）：
`CHECKED_RESULT_MISSING`、`AUTHORITATIVE_DATA_GAP`、`BINDING_KEY_EXPECTED_MISSING`、
`BINDING_UNOBSERVABLE`、3 条 `RESPONSE_UNCLASSIFIED`（行 10/12/36）、
2 条 `UNALIGNED_AGENT_TURN`（行 11 澄清 / 行 35 结束语）、
`DUPLICATE_QUESTION_ALIGNMENT`（题9 行 23/25）、
`CLEANING_SENSITIVE_CLASSIFICATION`（legacy raw 15 → cleaned 3，旧引擎未剥时间戳）。

## 8. 已知限制

- L1 事实抽取仅覆盖 `customerMarker` / `agentNo` / `applicationDate` / `productName` / `salesPerson`；
  其余 6 个绑定键恒不可观测（`BINDING_UNOBSERVABLE` 会显式列出）。
- 「知道一部分」类口语变体已覆盖，但 `uncoveredVagueSignals` 仍有 11 个候选未入词库
  （如「说不清」「记不清」「没细看」）；真实文本出现时 `VAGUE_SIGNAL_UNCOVERED` 仍会报出。
- 日期/数字/致谢等信息性回答（「1968，1121」「11月」「谢谢」）不属于五类应答词，
  仍判 `UNKNOWN` 并记 `RESPONSE_UNCLASSIFIED`（`WARN`，不阻断）。
- `RECONFIRM_WORDS` 同时含「没有听清」等拾音澄清词；探针按动作文本区分澄清与含糊补救，
  若出现新的澄清措辞需要同步该词表。
- `/api/qc/verify*` 不经治理管线（无 HITL、无审计落库），不得作为正式合规结论通道。
- 自建案例不落库、不进注册表；回归集落库依赖 `EvalArtifactStore`。

## 9. 相关文件

- `src/main/java/com/bank/qc/pipeline/DefectDetectionProbe.java`
- `src/main/java/com/bank/qc/pipeline/VerificationReport.java`
- `src/main/java/com/bank/qc/pipeline/ControlVariableLab.java`
- `src/main/java/com/bank/qc/pipeline/VerificationController.java`
- `src/main/java/com/bank/qc/pipeline/PipelineEvalGate.java`（`evaluateDefects`）
- `src/main/java/com/bank/qc/pipeline/RegressionCaseGenerator.java`（`fromFindings` / `generateFromVerification`）
- `src/test/java/com/bank/qc/VerificationProbeTest.java`
- 页面：自建案例质检页签 →「核实识别过程」
