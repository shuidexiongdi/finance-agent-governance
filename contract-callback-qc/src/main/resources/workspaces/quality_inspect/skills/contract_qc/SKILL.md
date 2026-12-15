# 契约回访质检技能 contract_qc

## 何时使用
用户提供契约回访转写文本并要求质检时使用。

## 输入
转写文本，每行格式建议为「坐席：...」或「客户：...」。

## 输出契约
严格输出 JSON，不要包裹 markdown 代码块：

```json
{
  "verdict": "PASS|FAIL|MANUAL_REVIEW",
  "riskLevel": "LOW|MEDIUM|HIGH",
  "summary": "一句话结论",
  "mandatoryItems": [{"code":"...","label":"...","passed":true,"evidence":"原文摘录"}],
  "issues": [{"code":"...","severity":"HIGH","lineNo":12,"quote":"原文","detail":"说明"}]
}
```

## 判定规则
- 任一必检项缺失 → FAIL / HIGH
- 命中任一禁用话术 → FAIL / HIGH
- 仅有轻微问题 → MANUAL_REVIEW / MEDIUM
- 全部通过 → PASS / LOW

## 权限与审计
- 本技能对 Agent 可见，但提交 FAIL 结论需 COMPLIANCE 角色人工审批。
- 所有调用自动记录 traceId、tenantId、userId 与决策路径。
