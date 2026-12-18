# 案例绑定提示的含义与多案例/诊断模式改造

## 1. 你看到的提示是什么意思

```
案例绑定失败（fail-closed）：3 个关键字段不一致，拒绝跨单比对
```

这是 L2 `CaseBindingGate` 的**防串单门禁**，不是解析错误、也不是文本格式问题。它比较「录音中可观测到的事实」与「工程内置的权威案例包」：

| 字段 | 系统（内置案例 CASE-2015-1680790） | 你的录音 |
|---|---|---|
| customerMarker | 1680790客户女士 | 尹爱华女士 |
| applicationDate | 2015-04-15 | 2026年10月31日 |
| productName | 前海盛世财富终身寿险（万能型） | 前海智慧优选2026A养老年金保险分红型 |

三者全不一致，因此 STRICT 模式拒绝判定。这是**正确行为**：如果拿 2015 年那张保单的系统数据去校验 2026 年尹爱华的录音，得到的 PASS/FAIL 都是伪造的。内置案例包的 `crossHints` 第 2 条本来就写着"与《回访语音文本_完整版.txt》并非同一案例，请勿混用"。

## 2. 配置在哪里（改造前）

- 案例数据：`src/main/resources/case/case-bundle.json`（caseId、bindingKeys、policyData、standardQuestions 等）
- 绑定字段：`src/main/java/com/bank/qc/pipeline/CaseBindingGate.java` 的 `KEY_TO_FACT`
- 加载位置：`src/main/java/com/bank/qc/pipeline/CaseBundleLoader.java` 的固定常量 `RESOURCE = "case/case-bundle.json"`

即：改造前确实只能质检内置的一个案例。

## 3. 本次改造（解除硬编码）

### 3.1 多案例注册

新增 `CaseBundleRegistry`（`src/main/java/com/bank/qc/pipeline/CaseBundleRegistry.java`）：

- 启动时扫描 `src/main/resources/case/bundles/*.json` 下所有案例包，按 `caseId` 索引；
- 未指定 `caseId` 时，按绑定一致字段数自动选择最匹配案例；
- 新增接口 `GET /api/qc/pipeline/cases` 列出全部已注册案例（caseId、题数、指纹、系统字段数）；
- 页面新增「案例包」下拉框（自动匹配 + 全部已注册案例）；
- 未发现外部案例包时自动回退内置案例，行为与改造前一致。

要支持新单，只需把该单的权威数据包（标准话术 + 保单/客户信息）整理成一个 JSON 放到 `case/bundles/` 目录，重启即可，**不需要改 Java 代码**。

### 3.2 双模式判定

主接口 `POST /api/qc/inspect` 与管线接口 `POST /api/qc/pipeline/inspect` 均新增两个字段：

| 字段 | 取值 | 含义 |
|---|---|---|
| `mode` | `STRICT`（默认） | 绑定不一致即 `CASE_MISMATCH`，不产生判定证据（原行为） |
| `mode` | `DIAGNOSTIC` | 绑定不一致时降级诊断：只跑 L4a 确定性红线，其余 25 条转人工 |
| `caseId` | 案例包 ID 或空 | 指定案例包；空则自动匹配 |

诊断模式的安全边界：

- **只跑不依赖系统数据的 L4a 红线层**（禁用话术、逐字红线），命中照常 FAIL、照常扣 30 分/事实、证据带原始行号；
- **L4b 系统数据层、L4c 语义层不运行**，25 条规则全部生成 `MANUAL` 证据，明确写"案例未绑定，权威数据/语义规则未判定"；
- verdict 只取 `FAIL`（确有红线）或 `MANUAL_REVIEW`（无红线），**绝不返回 PASS**；
- 页面在证据区显示橙色「诊断模式（非合规结论）」提示，说明不计入"满足规则"、不构成 PASS。

页面「非同案例真实文本」按钮现在自动切到 DIAGNOSTIC，可直接看这份 36 行真实录音的效果；切回 STRICT 可复现 fail-closed。

## 4. 验证结果（mvn clean test 全绿 + 端到端）

新增 `DiagnosticModeTest`（4 个用例）：

1. `STRICT` 对真实录音仍返回 `CASE_MISMATCH` 且 `judged=false`；
2. `DIAGNOSTIC` 对干净的真实录音返回 `MANUAL_REVIEW` / MEDIUM / 0 分 / 25 条人工项 / "非合规结论"；
3. `DIAGNOSTIC` 对注入 R23 红线的录音返回 `FAIL`，命中 R23 且证据带行号；
4. 案例注册表至少 1 个案例，目录接口可用。

## 5. 现在能/不能做什么

- 能：任意回访文本都能在页面上得到确定性红线扫描、解析诊断、应答分类、题目结构；不再被单案例绑定卡死。
- 能：把新保单的权威数据做成案例包放进 `case/bundles/`，即可用 STRICT 模式做正式质检。
- 不能：没有权威数据时给出合规 PASS —— 这正是诊断模式拒绝做的事。要正式结论必须补系统数据（问卷作答、换证编码、保单类型、回执日期等），不得用 LLM 补全。

## 6. 待补

- 尹爱华 2026 这单的系统数据包（保单/客户信息 + 该单标准话术）尚未提供，无法做 STRICT 正式判定。
- `case/bundles/` 目录目前为空，注册表回退到内置案例；放入新案例 JSON 后自动生效。
