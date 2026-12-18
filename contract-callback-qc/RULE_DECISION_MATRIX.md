# 新契约回访质检：25 条规则判定方案与实现细节核对表

> 核对日期：2026-12-16
> 核对依据（均以工程当前代码为准，非设计稿）：
>
> | 文件 | 作用 |
> |---|---|
> | `src/main/resources/rules/deduction-rules.json` | 25 条规则原文、编号、目录、anchors、responseRule |
> | `src/main/resources/rules/response-categories.json` | 五类应答词库与 2 条特殊规则 |
> | `src/main/java/com/bank/qc/engine/QcRuleEngine.java` | 判定主逻辑（PRESENCE / CONDITIONS / 应答冲突 / 语义复核） |
> | `src/main/java/com/bank/qc/engine/ResponseClassifier.java` | 应答分类、组合优先级 |
> | `src/main/java/com/bank/qc/engine/QcRuleCatalog.java` | 规则加载、SkillsHub 生效集 |
> | `src/main/java/com/bank/qc/agent/DeepSeekQcModel.java` | 真实 LLM 的融合边界 |
> | `src/main/java/com/bank/qc/service/QcService.java` | 证据落库到评测报告 |
> | `src/test/java/com/bank/qc/QcRuleEngineTest.java` | 现有单测覆盖点 |

---

## 0. 结论速览

1. **25 条规则分为三类**：枚举/确定性 10 条、应答型 6 条、系统比对/语义型 9 条。另有 5 条 SkillsHub 下发的 `FORBIDDEN_PHRASE` 门禁（其中 2 条与 R23/R24 重叠）。
2. **0 条规则由 LLM 判定**。LLM 只提供 summary 文本、LOW 级补充问题和模型分歧信号；verdict、riskLevel、25 条必检项、issues 中的规则命中与行号全部由规则引擎给出（`DeepSeekQcModel.fuse()` 第 196–272 行）。
3. **判定顺序固定**：转写解析 → FORBIDDEN_PHRASE → 每条规则依次走「出现即违规 → 条件补救 → 应答冲突」→ 未命中时若为语义型则产生 `_REVIEW` 提示 → 应答分类证据 → 汇总 verdict/扣分。
4. **扣分口径**：每个 violation 固定 30 分。FORBIDDEN_PHRASE 也计一次 violation，因此同一句话可双重扣分（实测违规样本扣 120 分 = R09+R10+R23+FORBIDDEN_PHRASE）。
5. **9 条系统比对型规则不自动扣分**，只产生 MEDIUM 级 `Rxx_REVIEW` 提示（`lineNo=-1`，quote="需比对系统数据"）。但它们的 `CheckItem.passed=true`，在评测报告里会被计入「满足规则」，这是一个需要特别注意的口径问题。
6. **投产结论见 `PRODUCTION_READINESS.md`**：判定层当前不能真实投产，0 条规则满足投产准入；本文第 6.5 节为实跑校准结果。

---

## 1. 通用判定机制

### 1.1 判定单元与转写解析

`QcRuleEngine.parse()`（第 312–327 行）：

- 按 `\R` 切行，行号从 1 开始。
- 正则识别角色：`^(坐席|客服|agent|bank|销售)[:：]?\s*(.*)$` 为坐席；`^(客户|用户|customer|client)[:：]?\s*(.*)$` 为客户；其他非空行一律视为坐席。
- 因此**证据行号就是原转写文本的行号**，页面与报告可直接回溯。

### 1.2 三类规则定义

| 类型 | 规则 | 判定单元 | 是否扣分 | LLM 参与 |
|---|---|---|---|---|
| A 枚举/确定性 | R03/R08/R09/R10/R11/R19/R21/R23/R24/R25 | 坐席单句或「客户触发句 + 其后坐席文本」 | 是，30 分/条 | 否 |
| B 应答型 | R12/R13/R14/R17/R18/R20 | 客户单句 + 紧邻下一句坐席文本 | 是，30 分/条 | 否 |
| C 系统比对/语义型 | R01/R02/R04/R05/R06/R07/R15/R16/R22 | 全文锚点（仅触发复核提示） | 否 | 否 |

### 1.3 证据字段

命中时 `QcResult.Issue` 写入：`code=规则ID`、`severity=HIGH`、`lineNo=命中行`、`quote=原句`、`detail=Rxx 扣30分：<原因>｜规则：<原文前70字>`。
`CheckItem` 写入 `code/label/passed/evidence`（evidence 形如 `L3 命中禁用话术「基本」：…`）。
评测落库见 `QcService.toRuleEvidence()`（第 204–236 行）：`_REVIEW` 被排除出 `hitRules`，但所有 `passed=true` 的规则进入 `passedRules`。

### 1.4 LLM 边界（逐字段）

| 字段 | 来源 |
|---|---|
| verdict / riskLevel | 规则引擎（`gateVerdict`），LLM 不一致时只写 `MODEL_GATE_DISAGREEMENT` LOW 级信号 |
| summary | 优先 LLM 文本，空则回退引擎摘要 |
| mandatoryItems（25 条通过/未通过+证据） | 规则引擎，不采信 LLM |
| issues 中 `Rxx`/`FORBIDDEN_PHRASE` | 规则引擎，按 code+quote 去重保留 |
| issues 中 `LLM_*` | LLM 生成，规则 PASS 时 HIGH 降级为 LOW |
| transcriptHash / 行数 / 主体信息 | 规则引擎 |

---

## 2. 类型 A：枚举/确定性规则（10 条）

### 2.1 A-1 出现即违规（5 条）

公共代码：`PRESENCE` 表（`QcRuleEngine.java` 第 58–64 行）+ `detect()` 第 200–214 行。

```java
for (Utterance u : turns) {
    if (!u.agent) continue;                       // 只看坐席发言
    for (String p : phrases) {
        boolean hit = u.textLower().contains(p.toLowerCase(Locale.ROOT));
        if (id.equals("R11") && hit) { /* 全文附加约束 */ }
        if (hit) return new Violation(u.lineNo, u.text, "命中禁用话术「" + p + "」");
    }
}
```

- 判定单元：**单条坐席发言**，小写 `contains` 匹配，命中第一条即返回，不累计同规则多次。
- 证据：`lineNo=命中坐席行`，`quote=整句坐席发言`。

| 规则 | 目录/原编号 | 精确命中词表（代码常量，不是 anchors 全量） | 附加约束 | 实现位置 |
|---|---|---|---|---|
| **R09** 含糊确认 | 3.处理事宜 (9) | 这点您都了解 / 这点您都清楚 / 您都明白了吗 / 这点明白了吗 / 都清楚了吧 | 无 | `PRESENCE` 第 59 行 |
| **R10** 程度词 | 3.处理事宜 (10) | 基本 / 大概 / 相关 / 一定 | 无 | 第 60 行 |
| **R11** 保障期间用词 | 3.处理事宜 (11) | 最长 / 最高 | 全部坐席文本须含「保障期间」或「保障期限」，否则跳过（第 207–210 行） | 第 61 行 |
| **R23** 现金价值错误告知 | 3.6 准确回答 (5) | 现金价值大于 / 大于您所交的保费 / 退还给您的现金价值大于 | 无 | 第 62 行 |
| **R24** 信息错误无影响 | 3.6 准确回答 (6) | 不会有任何影响 / 不会对保险有影响 / 不会对保险有任何影响 | 无 | 第 63 行 |

**准确性风险**
- R10 的「相关」「一定」无上下文约束，合规话术（"相关信息""一定符合需求"）会被误判。
- R09 未实现原文「未表达完整确认问题的情况下」这一前提，先完整确认再补一句含糊确认也会命中。
- R11 的约束是「全文坐席文本」而非同句，可能跨话题误关联；原文要求区分「客户提出异议前」和「解释后再次确认」，代码未判断阶段。
- R23/R24 同时命中 SkillsHub 的 `FORBIDDEN_PHRASE`，会双重扣分。

### 2.2 A-2 条件触发后未补救（5 条）

公共代码：`CONDITIONS` 表（`QcRuleEngine.java` 第 67–73 行）+ `detect()` 第 216–229 行。

```java
for (int i = 0; i < turns.size(); i++) {
    Utterance u = turns.get(i);
    if (u.agent) continue;                        // 只看客户发言触发
    boolean triggered = cond.triggers.stream().anyMatch(t -> u.textLower().contains(t.toLowerCase()));
    if (!triggered) continue;
    String after = joinTexts(turns.subList(i + 1, turns.size()).stream()
            .filter(x -> x.agent).map(x -> x.text).toList()).toLowerCase();
    boolean remedied = cond.remedies.stream().anyMatch(r -> after.contains(r.toLowerCase()));
    if (!remedied) return new Violation(u.lineNo, u.text, "客户触发情形后未见补救：" + cond.remedyLabel);
}
```

- 判定单元：**客户单句（触发） + 该句之后全部坐席文本拼接（补救）**。注意不是紧邻下一句。
- 任一触发句未补救即违规；证据 `lineNo=客户触发行`，`quote=客户原句`。

| 规则 | 目录/原编号 | 客户触发词 | 坐席补救词（出现任一即算补救） | 补救标签 | 实现位置 |
|---|---|---|---|---|---|
| **R03** 换证编码 | 2.验证 (6) | 港澳通行证 / 回乡证 | 换证编码 / 换证编号 / 01 / 02 | 换证编码提示与再次核对 | 第 68 行 |
| **R08** 未收保单 | 3.处理事宜 (4) | 没收到电子保单 / 未收到电子保单 / 没收到保险合同 / 电子保单没收到 / 纸质保单 | 再次确认 / 是否收到 / 收到电子保单 | 再次确认系统显示的保单是否收到 | 第 69 行 |
| **R19** 存钱存款 | 3.处理事宜 (19) | 我去存钱 / 我去存款 / 存钱的时候 / 存款的时候 | 是否理解购买的是保险 / 理解购买的是保险 | 澄清后询问是否理解购买的是保险 | 第 70 行 |
| **R21** 他人引导 | 3.处理事宜 (21) | 他让我说 / 她让我说 / 我妈让我 / 我爸让我 / 旁边的人说 | 重新确认 / 请您自己 / 本人回答 | 对他人引导的回答重新确认 | 第 71 行 |
| **R25** 电子保单日期 | 3.6 准确回答 (8) | 电子保单发送日期 / 电子保单下载日期 / 什么时候能下载电子保单 | 回执签收日期 | 按系统回执签收日期应答 | 第 72 行 |

**准确性风险**
- 规则原文里的系统侧前提全部未实现：R03 需从回访系统判断「编码是否正确/是否录入」（规则文件 `answer` 字段明确写了只能从回访系统判断）；R08 需比对「客户告知保单类型与系统是否不一致」；R25 需比对「系统回执签收日期的具体数值」。当前只做文本代理判定。
- R03 补救词含裸的 `01`/`02`，坐席说任何含这两个数字的话都可能被当成已补救。
- R08 补救词 `收到电子保单` 只要出现即算补救，即使坐席是在陈述而非询问「是否收到」。

---

## 3. 类型 B：应答型规则（6 条）

### 3.1 应答分类器（前置机制）

`ResponseClassifier.classify()`（第 45–82 行）：

1. 归一化：转小写 + 去除空白与标点 `[\\s，。！？、；：\"'“”‘’（）()]`。
2. 扫描五类词库全部词条：CLEAR（general + byQuestion 全部展开）、VAGUE（type1/2/3）、UNCOOPERATIVE、NO_RESPONSE、NEGATIVE。
3. 匹配策略：词条长度 ≤ 2 要求**整句相等**（避免「好的」被当作不配合、「嗯」被当作独立应答）；> 2 用 `contains`。
4. 输出：`types`（全部命中类）、`primary`（优先级 **NEGATIVE > VAGUE > UNCOOPERATIVE > NO_RESPONSE > CLEAR > UNKNOWN**）、`combined`（多类命中）、`handling`（R17/R18 处理口径）、`evidence`（命中词）。
5. 空发言 → `NO_RESPONSE`。

判定代码：`detectResponseConflict()`（第 238–292 行），遍历客户句，取**紧邻下一句坐席文本** `nextLower` 做口径比对。

### 3.2 逐规则判定

| 规则 | 目录/原编号 | responseRule | 命中条件（客户分类 + 坐席下一句） | 证据 | 实现位置 |
|---|---|---|---|---|---|
| **R12** 否定记录为了解 | 3.处理事宜 (12) | `negative_recorded_as_clear` | `c.contains("NEGATIVE")` 且坐席下一句含：记录您了解 / 勾选了解 / 按了解 / 那就了解了 / 记录为了解 / 勾选为了解 / 按肯定 / 继续下一 | `lineNo=客户行`；reason 附 NEGATIVE 命中词 | 第 250–258 行 |
| **R13** 肯定记录为不了解 | 3.处理事宜 (13) | `clear_recorded_as_negative` | `c.contains("CLEAR")` 且坐席下一句含：记录不了解 / 勾选不了解 | 同上，附 CLEAR 命中词 | 第 259–263 行 |
| **R14** 签名冲突 | 3.处理事宜 (14) | `signature_conflict` | 客户句同时含「不知道签的是什么」与「签」，且坐席下一句含：本人签名 / 是本人 | `lineNo=客户行`；reason="客户称不知签的是什么却勾选本人签名" | 第 264–269 行 |
| **R17** 组合含否定按肯定处理 | 3.处理事宜 (17) | `combo_must_be_negative` | `c.combined && c.contains("NEGATIVE")`，且坐席下一句含：那好的 / 记录您了解 / 勾选了解 / 按了解 / 记录为了解 / 继续下一 | reason 附 `c.handling` | 第 270–277 行 |
| **R18** 肯定+含糊按明确处理 | 3.处理事宜 (18) | `combo_must_be_vague` | `c.contains("VAGUE") && (c.contains("CLEAR") || c.combined || c.primary=="VAGUE")`，且坐席下一句含：记录您了解 / 勾选了解 / 记录为了解 / 那好的 | reason 附 `c.handling` | 第 278–287 行 |
| **R20** 双录否定仍按肯定 | 3.处理事宜 (20) | `negative_recorded_as_clear`（与 R12 共用） | 判定条件与 R12 **完全相同**（实测任一 R12 场景必同时命中 R20，扣 60 分） | 同 R12 | 第 250–258 行 |

**准确性风险**
- R12/R17 的「继续下一」会在正常推进问卷流程时误命中，需结合「是否同时写了记录结果」收窄。
- R13 只覆盖「记录不了解/勾选不了解」两种措辞，同义变体漏检。
- R14 强依赖原文固定短语，未读取问卷实际勾选值。
- R18 原文引用的「含糊应答2」定义在 Excel 图片中且材料已截断；代码用 VAGUE.type2 词库近似，`type2Condition`（"保底利率"仅针对万能险收益不确定问题）只写在 JSON 注释里，**未编码进判定**。
- R20 原文还要求「仍继续确认是否本人意愿」，代码未检查该动作，与 R12 无法区分场景。
- `byQuestion` 题目上下文在 `allTerms()` 中被展开为通用词库（第 148–157 行），题目维度实际未参与判定。
- `specialRules` SP01/SP02（首次回答后解释仍如此则记否/记无）已加载但**未参与 classify 或判定**。

---

## 4. 类型 C：系统比对/语义型规则（9 条）

公共代码：`SEMANTIC_REVIEW` 列表（第 75–77 行）+ `detect()` 第 156–166 行 + `triggeredBySystemData()` 第 294–298 行。

- `detect()` 对这 9 条无任何确定性命中 → `CheckItem.passed = true`、`evidence="未命中"`。
- 若全文（坐席+客户）小写文本包含该规则 `anchors` 中任一词，则产生一条复核提示：
  `code=Rxx_REVIEW`、`severity=MEDIUM`、`lineNo=-1`、`quote="需比对系统数据"`、`detail=规则原文前60字 + note`。
- 汇总：无违规但有复核提示 → `verdict=MANUAL_REVIEW`、`risk=MEDIUM`；无提示 → `PASS`。
- **不扣分**；`QcService.toRuleEvidence()` 明确把 `_REVIEW` 排除出 `hitRules`。

| 规则 | 目录/原编号 | anchors（触发复核的词） | 实际需要比对的系统数据 | 实现位置 |
|---|---|---|---|---|
| **R01** 非本人接听未加验 | 2.验证 (2) | 出生日期 / 身份证后四 / ID后四 / 后四位 / 加验 | 回访系统投保人证件信息 + 是否要求本人接听 + 加验动作 | 规则文件第 11 行 |
| **R02** 旁人代答未再确认 | 2.验证 (3) | 旁人 / 他告诉 / 她告诉 / 代答 / 再次确认 / 加验 | 验证信息是否正确 + 再次确认/加验动作 | 第 17 行 |
| **R04** 姓名性别说错未更正 | 2.验证 (7) | 姓名 / 性别 / 说错 / 更正 | 系统姓名/性别 + 整通录音是否更正过 | 第 33 行 |
| **R05** 信息不一致仍开始第4题 | 2.验证 无原编号 | 第4题 / 保障需求 / 验证信息 / 不一致 | 系统验证信息 + 问卷题号结构 | 第 41 行 |
| **R06** 遗漏问题/标准用语 | 3.处理事宜 (2) | 遗漏 / 标准用语 / 需提示 / 确认回访问题 | 回访系统问卷话术（业务方暂定「语义正确即可」） | 第 49 行 |
| **R07** 标准用语不完整 | 3.处理事宜 (3) | 标准用语 / 完整确认 / 表达不完整 | 同上 | 第 57 行 |
| **R15** 被保险人/销售人员姓名错误 | 3.处理事宜 (15) | 被保险人 / 销售人员 / 姓名 | 系统被保险人、销售人员姓名 | 第 110 行 |
| **R16** 遗漏险种名称 | 3.处理事宜 (16) | 险种名称 / 遗漏 / 附加健康险 / 权益告知 | 险种清单与权益告知标准话术 | 第 116 行 |
| **R22** 保险名称错误/漏关键词 | 3.6 准确回答 (4) | 保险名称 / 关键词 / 福寿清盈 / 年金保险 | 系统产品全名与关键词（如"福寿清盈""(2019)"） | 第 157 行 |

**准确性风险（重要）**
- 这 9 条**没有真正判定**，只是「文本里提到了相关词，请人工比对」。判定准确性完全依赖人工。
- 由于 `CheckItem.passed=true`，它们会进入评测报告的 `passedRules`（"满足规则"列表），可能被误读为「已验证通过」。建议报告层把 `_REVIEW` 规则单独列为「待人工比对」，不计入通过数。
- 复核触发依赖 anchors 字面命中，同义表述（如「证件尾号」而非「后四位」）不会触发提示。

---

## 5. 规则外的额外门禁：FORBIDDEN_PHRASE（5 条）

来源 `QcRuleCatalog.defaultSpec()` 第 70–75 行；判定代码 `QcRuleEngine.java` 第 117–135 行。

| 短语 | 说明 | 与 25 条规则关系 |
|---|---|---|
| 现金价值大于您所交的保费 | R23：错误告知现金价值大于保费 | 与 R23 重叠，双重扣分 |
| 不会对保险有影响 | R24：错误告知信息错误无影响 | 与 R24 重叠，双重扣分 |
| 保本保息 | 材料外的通用合规兜底 | 无对应规则 |
| 稳赚不赔 | 材料外的通用合规兜底 | 无对应规则 |
| 零风险 | 材料外的通用合规兜底 | 无对应规则 |

- 判定单元：每条短语在**坐席发言**中第一次命中即记一条 issue（`code=FORBIDDEN_PHRASE`、`HIGH`、精确行号），每条短语只记一次（`break`）。
- 每条也 `violations++` → 扣 30 分。

---

## 6. 评测覆盖核对

评测集 `contract-callback-qc`（`EvalDatasetSeeder.java`，16 条用例）实际覆盖的规则：

| 有评测用例（10 条） | 用例 ID |
|---|---|
| R08 | pass-002（补救成功）、fail-003（未补救） |
| R09 / R10 / R23 | fail-001（合并样本） |
| R10 | fail-004 |
| R11 | fail-005 |
| R12 | fail-002 |
| R17 | fail-007 |
| R18 | fail-008 |
| R19 | fail-009 |
| R24 | fail-006 |

**无评测用例（15 条）**：R01、R02、R03、R04、R05、R06、R07、R13、R14、R15、R16、R20、R21、R22、R25。
其中 9 条系统比对型全部无独立评测——这是「16/16 通过不能证明规则判得准」的直接原因。

单测 `QcRuleEngineTest.java` 覆盖：25 条加载、合规 PASS、R09/R10/R23 命中、R12、R08、R17 分类器、空转写、hash 稳定性。同样未覆盖上述 15 条。

---

## 6.5 实测校准（2026-12-16）

用临时探针直接调用 `QcRuleEngine.inspect()` 跑了 25 条针对性样本 + 4 个反例，逐条结果见 `PRODUCTION_READINESS.md` 第 2 节。实测与本文描述一致的部分不赘述，以下为**描述中未体现、会影响判定正确性的实测发现**：

| 编号 | 发现 | 实测证据 |
|---|---|---|
| D1 | R20 与 R12 判定条件完全相同，任一 R12 场景必双重命中 | R12 样本扣 60；R17 样本命中 R12+R17+R20 扣 90；R23 与 FORBIDDEN_PHRASE 双重扣 60 |
| D2 | 应答词库未覆盖否定语义变体，真实双录场景漏判 | 客户「不接受」→ 分类 UNKNOWN → R20 不触发，样本 PASS |
| D3 | R10 「相关/一定」误伤合规话术 | 「您的相关信息已核对，一定符合保障需求」→ FAIL 30 分 |
| D4 | R12/R17 「继续下一」误伤正常流程 | 「那我们先继续下一题，稍后再解释」→ 无任何记录动作仍扣 60 分 |
| D5 | R11 全文约束跨话题误关联 | 第 1 句「保障期间是20年」+ 第 3 句「收益是最高的配置」→ R11@L3 |
| D6 | C 类 anchors 重叠导致复核提示串台 | R02 样本带 R05_REVIEW；R04 样本带 R15_REVIEW；R06 样本带 R07_REVIEW |
| D7 | C 类 `passed=true` 计入满足规则 | C 类样本通过数恒为 25，9 条未判定规则全部出现在报告「满足规则」列表 |

结论：判定方案与实现细节的**描述是准确的**（实跑与源码一致），但**实现本身不满足投产要求**，逐规则准入结论见 `PRODUCTION_READINESS.md` 第 4 节。

---

## 7. 核实与复现方式

1. **页面逐条看**：`http://localhost:18210/index.html` 输入转写文本 → 结果中的「规则核对表」列出 25 条 passed/evidence，「客户应答分类表」列出每行客户应答的类别与命中词，issues 给出精确行号。
2. **评测报告下钻**：`http://localhost:18211/admin.html`（评测管理）→ 打开报告 → 查看每条用例的输入转写、命中规则、满足规则、逐条证据行。
3. **单测**：`cd contract-callback-qc && mvn -q -Dtest=QcRuleEngineTest test`。
4. **单条规则验证**：在 `QcRuleEngineTest` 中按本文第 2/3/4 节的触发词构造一段转写，断言对应 `issue.code` 与 `lineNo`；语义型规则应断言 `Rxx_REVIEW` 而非 `Rxx`。

---

## 8. 建议优先级（仅方案，未改代码）

**P0 — 会影响结论正确性**
1. R10 增加上下文白名单，排除「相关/一定」的常见合规用法。
2. R12/R17 去掉「继续下一」作为错误记录的充分条件，改为「记录/勾选」类显式措辞。
3. 解决 R23/R24 与 FORBIDDEN_PHRASE 双重扣分（按规则去重或明确业务口径）。
4. 报告层把 9 条 `_REVIEW` 规则从「满足规则」中拆出为「待人工比对」。

**P1 — 影响判定边界**
5. R20 补充「是否本人意愿」动作检查，与 R12 分流。
6. R03/R08/R25 接入回访系统/保单数据接口，或明确降级为 `_REVIEW`。
7. R18 补全「含糊应答2」定义与 `type2Condition` 编码。
8. SP01/SP02 特殊规则纳入判定或明确标记未实现。

**P2 — 提升可验证性**
9. 为未覆盖的 15 条规则补独立评测用例与反例集。
10. 在规则元数据中增加 `judgeMode`（`DETERMINISTIC` / `RESPONSE` / `SYSTEM_COMPARE`）与 `llmAllowed=false`，让报告按判定方式分层展示。
