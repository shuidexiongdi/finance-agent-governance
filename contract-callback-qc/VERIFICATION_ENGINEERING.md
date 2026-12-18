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

### 2.1 每一步如何识别、如何保证正确（显式化）

每步在报告 `trace[]` 中固定包含 `step / name / how / artifact / result / guarantee` 六个字段；
静态口径也可从 `GET /api/qc/verify/classes` 的 `steps` 获取；页面「识别过程 6 步（如何识别 / 正确性保证）」直接展示两列。
控制变量每次执行追加 `3.<算子>` 行，同样带 `how/guarantee`。

| 步 | 如何识别（输入 → 操作） | 正确性保证（判据 → 不成立时的缺陷码/门禁） |
|---|---|---|
| 1 | 逐行识别显式角色标记（坐席：/客户：）；剥离 `(N分N秒)` 时间戳；无角色行只登记元信息/不可判定，不兜底；保留原始行号；从元信息与坐席正文抽取客户、工号、投保日期、产品、销售人员事实 | 无角色行→`ROLE_MARKER_MISSING`(ERROR)；正文残留时间戳→`TIMESTAMP_IN_BODY`(ERROR)；证据行号越界/空行→`EVIDENCE_LINE_BROKEN`(ERROR)；抽取事实不在权威字段中→`FACT_NOT_AUTHORITATIVE`(WARN) |
| 2 | 用本次输入重新执行引擎，把解析/分类/锚点/对齐/清洗对照写入 `Diagnostics` 一等产物；对每条应答用 `ResponseClassifier` 现场独立复算并比对诊断值 | 诊断≠独立复算→`CLASSIFICATION_NOT_REPRODUCIBLE`(ERROR)；全量可回放，不依赖缓存或人工描述 |
| 3 | 8 个算子每次只改一个输入维度（去元信息/去时间戳/去角色标记/角色互换/应答全明确/应答全含糊/轮次反转/截断后半），比较基线 vs 变异指标；未覆盖含糊候选词由分类器现场判定 | 每个算子有明确预期判据，不成立即登记对应缺陷码并计入缺陷门禁；成立也以 `INFO` 留痕、可被证伪；`STRIP_META`/`STRIP_TIMESTAMP` 在原始文本上做行级/正则删除，避免连带误报 |
| 4 | 标准话术模板渲染并检查与逐字话术一致；2-gram 相似度（阈值 0.35）把坐席句对齐到标准题；按题构建 QuestionUnit（应答序列 + 解释/再确认动作），检查题序、重复题与证据行号 | 渲染≠逐字→`TEMPLATE_VERBATIM_MISMATCH`(ERROR)；未对齐/题号逆序/重复发问逐条带行号登记；对齐率<0.6→`ALIGNMENT_LOW_COVERAGE`(WARN)；补救链截断/丢失→D4 类 ERROR/WARN |
| 5 | 读取 25 条规则元数据（`layer` / `judgeMode` / `requiredData`），检查规则归属层与所需数据；权威缺口显式登记；每条 finding 归属到具体判定层 | 规则元数据版本化；缺数据→`AUTHORITATIVE_DATA_GAP` / `CHECKED_RESULT_MISSING`(WARN) 转人工，不由 LLM 补全；每条 finding 必带 `attribution` |
| 6 | 把本案例包（跟单标准话术 + 保单/客户信息）作为唯一权威基准：绑定门禁比对关键字段期望 vs 录音观测；检查基准自身话术渲染/勾选/缺口/口径冲突；反查引擎抽取事实是否落在权威值内 | 关键字段不一致→`BINDING_FIELD_MISMATCH` / `BINDING_REJECTED`(BLOCKER) fail-closed；可观测<2→`INSUFFICIENT_EVIDENCE`；不可观测不当一致→`BINDING_UNOBSERVABLE`(WARN)；核实报告永不产出 verdict；缺陷门禁要求 6 步完整且 0 条 `BLOCKER`/`ERROR` |

### 2.2 逐步自证账本：每一步如何识别、凭什么正确、什么会推翻

`trace[]` 是兼容视图（静态说明 + 本次产物）。真正让「我能准确识别」可被逐步审计的是
`report.recognitionSteps[]`（模型 `RecognitionStep`，schema `recognition-step/1.0`）。
每一步都显式给出六要素，缺一即 `selfContained=false`：

| 要素 | 字段 | 含义 |
|---|---|---|
| ① 识别问题 | `question` | 这一步在回答什么 |
| ② 权威输入 | `authority` / `inputs[]` | 用什么当权威、本次实际输入快照；权威只来自本单原文与系统数据，`llmRole=NONE` |
| ③ 判定准则 | `method` / `checkpoints[]` | 用什么方法识别；逐项核对点含 `criterion / expected / observed / outcome / lineNos / evidence` |
| ④ 结论 | `conclusion` | 本次输入下的实际结论，引用本次 finding 计数与行号 |
| ⑤ 正确性保证 | `guarantees[]` | 6 类保证：确定性复算 / 权威反查 / 交叉验证 / 控制变量 / 失败关闭 / 可回指 |
| ⑥ 可证伪条件 | `falsifier` | 什么情况下这一步的结论被推翻、如何复核 |

- 每个控制变量算子再追加一条 `3.<算子>` 步骤，把「单变量假设 → 期望 → 基线/变异实测 → 成立或证伪」留痕；
  因此账本步数通常为 `6 + 8 = 14`。
- 汇总见 `report.recognitionGuarantee`：`steps / selfContainedSteps / allSelfContained / byGuarantee / byPhase / authorityInferenceByLlm`。
- 每步快照带 `status`（`未通过` / `通过 · 有说明` / `通过`），由核对点结果直接推导，供人一眼分辨。
- 页面「核实过程（6 步）」只展示 6 个主步骤；每个算子明细折进控制变量表（符合预期一行，不符合才展开基线/变异指标）。
- 纪律：账本只回答「引擎看到的是否正确」，不产出 verdict；任一步 `selfContained=false` 即视为识别过程未显式化。

### 2.3 人话摘要（结论先行）

`report.humanSummary`（随 `report.snapshot()` 输出，仍不含 verdict）把机器口径翻译成「先结论、再留意」：

| 字段 | 含义 |
|---|---|
| `headline` | 一句话结论，且**强制限定适用范围**：识别完整且 0 阻断 →「6 步识别过程全部走通，机器识别过程可复核；…（仅评机器有没有看对，不代表这单合规或违规）」；有阻断 →「发现 N 项阻断级识别缺陷，机器识别暂不可采信，需先修复；（仅评识别过程，不代表这单合规或违规）」；未走完同理 |
| `trust` / `trustScope` / `tone` | `trust`=`可采信`/`暂不可采信`；`trustScope` 明示「仅指机器对识别材料的判读过程，不含合规/违规结论」；`tone`=`ok`/`warn`/`no` |
| `explain` | 「这份核实只说明机器有没有看对识别材料，不给出合规或违规结论；合规结论请走质检主接口。」 |
| `blockingReasons[]` | **阻断原因置顶**：不可采信时首屏直接列出每条阻断缺陷的人话标题与说明，不再让人从「已人工确认口径」里翻找 |
| `attention[]` | 需要人工留意的 WARN/ERROR/BLOCKER 类缺陷，按 code 聚合：`severity / code / title（中文标题）/ detail（人话说明，含行号与举例）/ lineNos`，按严重度排序 |
| `confirmed[]` | 已人工确认的口径（`QUALITY_CONFLICT_MANUAL` / `BINDING_MANUAL_CONFLICT`），同一说明只展示一条 |
| `stats` | `total / blocking / warn / info` |

口径一致性约束（测试锁定）：

- 步骤 6 的「N 个一致 / N 个录音未提及 / N 个不一致」一律取 `BindingResult` 实际数量与中文字段名（不数 finding 条数）；
- 步骤 5 写实数「N 项系统数据缺口 / N 题问卷勾选缺失（聚合为 1 条告警）」，不把聚合告警条数当缺口数；
- 步骤 3 的旧引擎清洗差异写「通过（已解释）」，不出现判定结论词（`MANUAL_REVIEW` 等）；
- 核对点的「期望/实测/结果」用人话，原始缺陷码只保留在技术细节折叠区与 `evidence`/`findingCodes` 字段。
- 未通过步骤的 `displayConclusion` 必须带原因：优先取本步关联缺陷的人话说明，无缺陷码时回退到未通过核对点的期望/实测。

### 2.4 用例级明细（从统计回到当前用例）

账本不能只给「32 轮 / 37 行」这类统计，必须能展开看到**当前这一单**逐项执行产物。
`RecognitionStep.caseEvidence[]`（schema `recognition-step/1.0`）为每步携带一张或多张明细表：

| 步骤 | 明细表（当前用例实测行数） |
|---|---|
| 1 输入契约 | 逐句解析（32 行：原文行/角色/时间戳/原文/规范化正文/识别事实）、未计入对话的行（3 行）、抽取事实（6 项） |
| 2 引擎内部状态 | 应答分类逐条（16 条：原话/主类/组合类/处理/命中词/复算）、规则锚点命中逐处 |
| 3 控制变量 | 旧引擎清洗对照、每个算子的「指标/实验前/实验后/是否变化」逐项表 |
| 4 交叉验证 | 坐席话逐句对齐（16 句：命中题/相似度/是否采用）、题目级判定单元（13 题：客户应答逐条/解释再确认/勾选/证据行） |
| 5 责任矩阵 | 规则判定责任（25 条：所需数据/本单数据状态/是否允许 LLM）、缺口逐项登记 |
| 6 权威反查 | 绑定键逐键对照（6~10 个：字段/系统期望/录音观测/判定/脱敏白名单）、口径冲突逐条 |

页面每步展开后先显示明细表（第一张默认展开，表格限高可滚动），行号可点击跳回①转写文本对应行。
明细由 `CaseEvidenceRows` 只读投影生成，不新增判定；`VerificationProbeTest` 断言六步明细均非空、列数一致、行号可回指。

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

`report` 内新增 `humanSummary`（见 §2.3），页面最上方先展示「一句话结论 + 请人工留意 / 已人工确认」；
`report.trace[]` 每行：`step / name / how / artifact / result / guarantee`；
`GET /api/qc/verify/classes` 的 `steps` 返回同一份静态口径（step/name/how/guarantee）。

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

- `src/main/java/com/bank/qc/pipeline/DefectDetectionProbe.java`（`STEP_SPECS` + `fillRecognition` + 控制变量逐步账本）
- `src/main/java/com/bank/qc/pipeline/RecognitionStep.java`（逐步自证模型与 6 类保证）
- `src/main/java/com/bank/qc/pipeline/VerificationReport.java`
- `src/main/java/com/bank/qc/pipeline/ControlVariableLab.java`
- `src/main/java/com/bank/qc/pipeline/VerificationController.java`
- `src/main/java/com/bank/qc/pipeline/PipelineEvalGate.java`（`evaluateDefects`）
- `src/main/java/com/bank/qc/pipeline/RegressionCaseGenerator.java`（`fromFindings` / `generateFromVerification`）
- `src/test/java/com/bank/qc/VerificationProbeTest.java`
- 页面：自建案例质检页签 →「核实识别过程」
