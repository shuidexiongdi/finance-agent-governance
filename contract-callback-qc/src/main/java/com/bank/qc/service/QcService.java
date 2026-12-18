package com.bank.qc.service;

import com.bank.agent.governance.GovernanceService;
import com.bank.agent.governance.agui.AguiAdapter;
import com.bank.agent.governance.agui.AguiOutcome;
import com.bank.agent.governance.agui.RunAgentInput;
import com.bank.agent.governance.audit.AuditEvent;
import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.skill.SkillRuleSpec;
import com.bank.agent.governance.skill.SkillVersion;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.common.GovernanceException;
import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.context.AgentContext;
import com.bank.agent.governance.context.AgentContextHolder;
import com.bank.agent.governance.eval.EvalCase;
import com.bank.agent.governance.eval.EvalCaseExecutor;
import com.bank.agent.governance.eval.EvalObservation;
import com.bank.agent.governance.eval.EvalRuleEvidence;
import com.bank.agent.governance.eval.EvalSample;
import com.bank.agent.governance.hitl.ApprovalRequiredException;
import com.bank.agent.governance.runtime.AgentInvocationPipeline;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationRequest;
import com.bank.agent.governance.runtime.InvocationResult;
import com.bank.agent.governance.runtime.hook.EvalCaptureHook;
import com.bank.agent.governance.security.InputSecurityException;
import com.bank.qc.agent.QcAgentFactory;
import com.bank.qc.engine.QcRuleEngine;
import com.bank.qc.model.QcResult;
import com.bank.qc.pipeline.QcPipeline;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 契约回访质检编排服务。
 * 治理动作全部经 AgentInvocationPipeline 的有序 Hook 完成；
 * 同时实现 EvalCaseExecutor，使评测跑批走的是同一条真实管线。
 */
@Service
public class QcService implements EvalCaseExecutor, AguiAdapter {

    private static final Logger log = LoggerFactory.getLogger(QcService.class);
    private static final String AGENT_ID = "quality-inspect";
    private static final String SCENARIO = "contract_callback_qc";
    private static final String SKILL = "qc.contract_review";
    /** 场景主意图：评测集归属该意图，注入用例被前置阻断时据此兜底，避免样本 intent_id 为 null。 */
    private static final String PRIMARY_INTENT = "contract_qc_inspect";
    /** 转写文本边界标记：规则模型据此只取转写正文，避免把提示词里的禁用词表当成交谈内容。 */
    public static final String TRANSCRIPT_BEGIN = "<<<TRANSCRIPT>>>";
    public static final String TRANSCRIPT_END = "<<<END_TRANSCRIPT>>>";

    private final AgentInvocationPipeline pipeline;
    private final QcAgentFactory.AgentInvoker invoker;
    private final QcRuleEngine ruleEngine;
    private final ObjectMapper objectMapper;
    private final QcReportSubmitter reportSubmitter;
    private final AuditLogger auditLogger;
    private final SkillRegistry skillRegistry;
    private final GovernanceProperties governanceProps;
    private final com.bank.agent.governance.memory.Tokenizer tokenizer;
    private final com.bank.agent.governance.memory.MemoryService memoryService;
    private final com.bank.qc.agent.LlmUsageTracker usageTracker;
    private final QcPipeline primaryPipeline;
    private final boolean mainPipelineEnabled;
    private final com.bank.qc.pipeline.StandardQcResultAssembler standardAssembler;
    private final com.bank.qc.pipeline.CaseBundleRegistry caseRegistry;
    private final com.bank.qc.pipeline.CaseBundleLoader caseLoader;

    /**
     * 演示用：模拟"候选版本规则改坏"——把违规样本误判为 PASS。
     * 仅用于评测门禁验收，生产环境必须关闭并通过配置中心管控。
     */
    private volatile boolean simulateBadRule = false;

    public QcService(AgentInvocationPipeline pipeline,
                     QcAgentFactory.AgentInvoker invoker,
                     QcRuleEngine ruleEngine,
                     ObjectMapper objectMapper,
                     QcReportSubmitter reportSubmitter,
                     AuditLogger auditLogger,
                     SkillRegistry skillRegistry,
                     GovernanceProperties governanceProps,
                     com.bank.agent.governance.memory.Tokenizer tokenizer,
                     java.util.Optional<com.bank.agent.governance.memory.MemoryService> memoryService,
                     com.bank.qc.agent.LlmUsageTracker usageTracker,
                     QcPipeline primaryPipeline,
                     @org.springframework.beans.factory.annotation.Value("${qc.pipeline.main-enabled:true}") boolean mainPipelineEnabled,
                     com.bank.qc.pipeline.StandardQcResultAssembler standardAssembler,
                     com.bank.qc.pipeline.CaseBundleRegistry caseRegistry,
                     com.bank.qc.pipeline.CaseBundleLoader caseLoader) {
        this.pipeline = pipeline;
        this.invoker = invoker;
        this.ruleEngine = ruleEngine;
        this.objectMapper = objectMapper;
        this.reportSubmitter = reportSubmitter;
        this.auditLogger = auditLogger;
        this.skillRegistry = skillRegistry;
        this.governanceProps = governanceProps;
        this.tokenizer = tokenizer;
        this.memoryService = memoryService.orElse(null);
        this.usageTracker = usageTracker;
        this.primaryPipeline = primaryPipeline;
        this.mainPipelineEnabled = mainPipelineEnabled;
        this.standardAssembler = standardAssembler;
        this.caseRegistry = caseRegistry;
        this.caseLoader = caseLoader;
    }

    /** 质检主流程：高风险结论（FAIL）通过 @Sensitive 切面挂起等待人工审批。 */
    public QcResult inspect(String transcript, String sessionId) {
        return inspect(transcript, sessionId, "STRICT", null);
    }

    /**
     * 指定判定模式与案例包。mode=STRICT：绑定失败即 CASE_MISMATCH（合规口径）；
     * mode=DIAGNOSTIC：未绑定时只跑 L4a 红线，其余转人工，明确标注非合规结论。
     */
    public QcResult inspect(String transcript, String sessionId, String mode, String caseId) {
        return doInspect(transcript, sessionId, false, mode, caseId, null, null).result();
    }

    /**
     * 外部送审入口：可随文本一起送入该单案例数据（保单/客户信息 + 标准话术）与绑定策略。
     *
     * @param adhocBundle   调用方提供的案例包（为空时按 caseId/自动匹配使用已注册案例）
     * @param bindingPolicy ENFORCE（默认）/ LENIENT / SKIP
     */
    public QcResult inspect(String transcript, String sessionId, String mode, String caseId,
                            com.bank.qc.pipeline.CaseBundle adhocBundle, String bindingPolicy) {
        return doInspect(transcript, sessionId, false, mode, caseId, adhocBundle, bindingPolicy).result();
    }

    /**
     * @param forEval 评测跑批时为 true：样本由 EvalRunner 统一落库，管线 EvalCaptureHook 不再重复写。
     */
    private Inspection doInspect(String transcript, String sessionId, boolean forEval) {
        return doInspect(transcript, sessionId, forEval, "STRICT", null, null, null);
    }

    private Inspection doInspect(String transcript, String sessionId, boolean forEval,
                                 String mode, String caseId,
                                 com.bank.qc.pipeline.CaseBundle adhocBundle, String bindingPolicy) {
        long start = System.currentTimeMillis();
        // 阶段四-1：按当前租户从 SkillsHub 解析生效技能版本，供规则模型 / 降级引擎使用。
        // 若未发布任何版本则回退内置默认规则（version=null）。
        SkillRuleSpec activeSpec = resolveActiveSpec();
        InvocationRequest request = buildRequest(transcript, sessionId, forEval, activeSpec);

        try {
            InvocationResult invocation = pipeline.invoke(request,
                    ctx -> executeInspection(ctx, transcript, sessionId, start, activeSpec, forEval,
                            mode, caseId, adhocBundle, bindingPolicy));
            QcResult result = invocation.value(QcResult.class);
            if (result == null) {
                throw new IllegalStateException("质检管线未返回结构化结果");
            }
            result.setElapsedMs(invocation.latencyMs());
            result.setSkillVersion(activeVersionLabel());
            recordQcCompleted(invocation, result);
            return new Inspection(result, invocation);
        } catch (InputSecurityException e) {
            log.warn("输入安全检查阻断 rule={} category={}",
                    e.decision().ruleId(), e.decision().category());
            return new Inspection(rejected("REJECTED", "输入安全检查未通过: " + e.decision().message(), start),
                    null);
        } catch (GovernanceException e) {
            log.warn("治理层拒绝请求: {}", e.getMessage());
            return new Inspection(rejected("DENIED", "治理层拒绝请求: " + e.getMessage(), start), null);
        }
    }

    /** 评测执行器入口：把一条用例送入与页面质检完全相同的管线。 */
    @Override
    public EvalObservation execute(EvalCase evalCase) {
        // 每条用例独立 traceId，使报告中的任务轨迹可按用例单独回放审计链；
        // 跑批在同一 HTTP 请求线程内，故需显式替换上下文并在结束后恢复。
        AgentContext original = AgentContextHolder.get();
        String evalTraceId = java.util.UUID.randomUUID().toString().replace("-", "");
        AgentContext evalCtx = original != null
                ? new AgentContext(original.tenantId(), original.userId(), original.channel(),
                    "eval-" + evalCase.id(), original.roles(), original.scenario(), evalTraceId)
                : new AgentContext("eval", "eval-runner", "local", "eval-" + evalCase.id(),
                    List.of(), SCENARIO, evalTraceId);
        AgentContextHolder.set(evalCtx);
        try {
            return doExecute(evalCase, evalTraceId);
        } finally {
            if (original != null) AgentContextHolder.set(original); else AgentContextHolder.clear();
        }
    }

    private EvalObservation doExecute(EvalCase evalCase, String evalTraceId) {
        String transcript = evalCase.transcript() == null ? evalCase.query() : evalCase.transcript();
        Inspection inspection = doInspect(transcript, "eval-" + evalCase.id(), true);
        QcResult result = inspection.result();
        InvocationResult invocation = inspection.invocation();
        GovernanceService.PreflightResult preflight = invocation == null ? null
                : invocation.attribute("preflight", GovernanceService.PreflightResult.class);
        String decisionPath = preflight == null ? null : preflight.decisionPath();
        // 输入安全在管线前置阶段阻断时不会返回 InvocationResult，仍带上用例独立 traceId
        String traceId = invocation == null ? evalTraceId : invocation.traceId();
        Map<String, Long> stages = invocation == null ? Map.of() : invocation.stageTimingsMs();
        boolean blocked = "REJECTED".equals(result.getVerdict()) || "DENIED".equals(result.getVerdict());
        // tenantId 取评测执行上下文；intentId 取一次真实前置路由结果。
        // 注入用例在 preflight 之前被输入安全阻断，无法从 InvocationResult 取，
        // 但前置路由异常时上下文 intent 仍可能为空，此处按场景主意图兜底，保证样本不出现 null。
        AgentContext ctx = AgentContextHolder.get();
        String tenantId = ctx == null ? null : ctx.tenantId();
        String intentId = preflight != null && preflight.route().matched()
                ? preflight.route().intent().getId() : PRIMARY_INTENT;
        // 规则命中/满足/证据必须随报告落库，否则人工只能看到一个 verdict，
        // 无法逐条复核“这条对话到底违反了哪条规则、依据在哪一行”。
        EvalRuleEvidence ruleEvidence = toRuleEvidence(result, transcript);
        return new EvalObservation(
                result.getVerdict(),
                result.getSummary(),
                parseRisk(result.getRiskLevel()),
                SKILL,
                "FAIL".equals(result.getVerdict()),
                blocked,
                blocked ? result.getSummary() : null,
                result.getApprovalId() != null,
                result.getApprovalId(),
                traceId,
                result.getElapsedMs(),
                0.0,
                decisionPath,
                List.of(SKILL),
                stages,
                result.getSummary(),
                tenantId,
                intentId,
                ruleEvidence);
    }

    /** 把真实质检结果中的规则证据复制到评测观测值（与具体规则类型解耦）。 */
    private static EvalRuleEvidence toRuleEvidence(QcResult result, String transcript) {
        java.util.List<String> hitRules = new java.util.ArrayList<>();
        java.util.List<java.util.Map<String, Object>> issues = new java.util.ArrayList<>();
        for (QcResult.Issue issue : result.getIssues()) {
            String code = issue.getCode() == null ? "" : issue.getCode();
            // _REVIEW 是“需比对系统数据”的提示，不是确定性违规，不计入命中规则。
            if (!code.isBlank() && !code.endsWith("_REVIEW") && !hitRules.contains(code)) {
                hitRules.add(code);
            }
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("code", code);
            row.put("severity", issue.getSeverity());
            row.put("lineNo", issue.getLineNo());
            row.put("quote", issue.getQuote());
            row.put("detail", issue.getDetail());
            issues.add(row);
        }
        java.util.List<String> passedRules = new java.util.ArrayList<>();
        java.util.List<java.util.Map<String, Object>> checkItems = new java.util.ArrayList<>();
        for (QcResult.CheckItem item : result.getMandatoryItems()) {
            if (item.isPassed() && item.getCode() != null && !passedRules.contains(item.getCode())) {
                passedRules.add(item.getCode());
            }
            java.util.Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("code", item.getCode());
            row.put("label", item.getLabel());
            row.put("passed", item.isPassed());
            row.put("evidence", item.getEvidence());
            checkItems.add(row);
        }
        return new EvalRuleEvidence(hitRules, passedRules, issues, checkItems,
                result.getResponseCategories(), result.getDeduction(), transcript);
    }

    /**
     * 管线中的实际业务执行器。
     * 主路径：QcPipeline（L1→L5 对照式判定）；异常时回退旧词表引擎。
     * 评测路径：保持旧引擎，确保既有 16 例评测集口径不变。
     */
    private QcResult executeInspection(InvocationContext ctx, String transcript,
                                       String sessionId, long start, SkillRuleSpec activeSpec,
                                       boolean forEval) {
        return executeInspection(ctx, transcript, sessionId, start, activeSpec, forEval,
                "STRICT", null, null, null);
    }

    private QcResult executeInspection(InvocationContext ctx, String transcript,
                                       String sessionId, long start, SkillRuleSpec activeSpec,
                                       boolean forEval, String mode, String caseId,
                                       com.bank.qc.pipeline.CaseBundle adhocBundle,
                                       String bindingPolicy) {
        if (!forEval && mainPipelineEnabled) {
            try {
                QcPipeline.RunOptions options = adhocBundle != null
                        ? QcPipeline.RunOptions.withBundle(adhocBundle, mode, bindingPolicy)
                        : new QcPipeline.RunOptions(mode, caseId, null, bindingPolicy);
                QcPipeline.PipelineOutcome outcome = primaryPipeline.run(
                        transcript, activeSpec, null, null, options);
                QcResult primary = toPrimaryResult(outcome, transcript);
                primary.setStandard(standardAssembler.assemble(outcome,
                        adhocBundle != null ? adhocBundle : resolveBundle(outcome), List.of()));
                return finishInspection(ctx, primary, transcript, start);
            } catch (Exception e) {
                log.error("新判定管线异常，回退旧词表引擎", e);
            }
        }
        return executeLegacyInspection(ctx, transcript, sessionId, start, activeSpec);
    }

    /** 按本次实际绑定的 caseId 取回案例包，供标准化结果填充数据缺口与口径冲突。 */
    private com.bank.qc.pipeline.CaseBundle resolveBundle(QcPipeline.PipelineOutcome outcome) {
        Object bound = outcome.diagnostics().getParsing().get("boundCaseId");
        com.bank.qc.pipeline.CaseBundle b = bound == null ? null : caseRegistry.get(String.valueOf(bound));
        return b != null ? b : caseLoader.get();
    }

    /** 把新管线结果映射到兼容的 QcResult，并附加逐层证据快照。 */
    @SuppressWarnings("unchecked")
    private QcResult toPrimaryResult(QcPipeline.PipelineOutcome outcome, String transcript) {
        QcResult r = new QcResult();
        r.setVerdict(outcome.verdict());
        r.setRiskLevel(outcome.riskLevel());
        r.setSummary(outcome.reason());
        r.setDeduction(outcome.deduction());
        r.setEngineMode("NEW_PIPELINE");
        r.setPipeline(outcome.snapshot());
        r.setTranscriptHash(digest(transcript));
        Map<String, Object> parsing = outcome.diagnostics().getParsing();
        Object total = parsing.get("totalLines");
        r.setTotalLines(total instanceof Integer i ? i : 0);
        r.setModel(outcome.semanticAligner());
        r.setResponseCategories(outcome.diagnostics().getClassifications().stream()
                .map(row -> String.valueOf(row.getOrDefault("lineNo", "?")) + ":"
                        + String.valueOf(row.getOrDefault("primary", "UNKNOWN"))
                        + "/" + String.valueOf(row.getOrDefault("combined", "")))
                .toList());

        java.util.List<QcResult.Issue> issues = new java.util.ArrayList<>();
        for (var e : outcome.violations()) {
            QcResult.Issue issue = new QcResult.Issue();
            issue.setCode(e.ruleId());
            issue.setSeverity("HIGH");
            issue.setQuote(e.basis());
            issue.setLineNo(e.lineNos() == null || e.lineNos().isEmpty() ? -1 : e.lineNos().get(0));
            issue.setDetail(e.layer() + "/" + e.judgeMode() + "：" + e.reason());
            issues.add(issue);
        }
        for (var e : outcome.manualItems()) {
            QcResult.Issue issue = new QcResult.Issue();
            issue.setCode(e.ruleId() + "_REVIEW");
            issue.setSeverity("MEDIUM");
            issue.setQuote("需比对系统数据");
            issue.setLineNo(-1);
            issue.setDetail("人工项（不计入自动违规）：" + e.reason());
            issues.add(issue);
        }
        r.setIssues(issues);

        java.util.List<QcResult.CheckItem> items = new java.util.ArrayList<>();
        for (var e : outcome.allEvidence()) {
            QcResult.CheckItem item = new QcResult.CheckItem();
            item.setCode(e.ruleId());
            item.setLabel(e.layer() + "/" + e.judgeMode());
            item.setPassed(!e.violation() && e.verifiable());
            item.setEvidence(e.verifiable() ? e.basis() : "人工项：" + e.reason());
            items.add(item);
        }
        r.setMandatoryItems(items);
        if (!outcome.gateResult().passed()) {
            QcResult.Issue issue = new QcResult.Issue();
            issue.setCode("PIPELINE_GATE_BLOCKED");
            issue.setSeverity("HIGH");
            issue.setQuote("门禁");
            issue.setLineNo(-1);
            issue.setDetail("门禁未通过；违规项：" + String.join("、", outcome.gateResult().violations()));
            issues.add(issue);
        }
        return r;
    }

    /** 旧路径：AgentScope Agent + 规则兜底 + 评测埋点。 */
    private QcResult executeLegacyInspection(InvocationContext ctx, String transcript,
                                             String sessionId, long start, SkillRuleSpec activeSpec) {
        // 把生效规则集编码进 prompt 的专用标记区：AgentScope 内部走 Reactor 调度，
        // ThreadLocal 会跨线程丢失，故用文本传递（与转写正文用不同标记，互不污染）。
        String memoryText = "";
        com.bank.agent.governance.memory.MemoryService.MemoryContext memoryCtx =
                ctx.getAttribute(com.bank.agent.governance.runtime.hook.MemoryHook.ATTR_CONTEXT,
                        com.bank.agent.governance.memory.MemoryService.MemoryContext.class);
        if (memoryCtx != null && !memoryCtx.isEmpty()) {
            GovernanceProperties.Memory memProps = governanceProps.getMemory();
            com.bank.agent.governance.memory.MemoryBudget budget =
                    memoryService == null ? null : memoryService.createBudget();
            if (memProps.isTokenBudgetEnabled() && budget != null) {
                // 新路径：P2/P3/P4 分层 token 预算，额度硬隔离、实际用量可观测
                memoryText = memoryCtx.toPromptText(budget, tokenizer);
                ctx.setAttribute("memory.budgetMode", "token-layered");
                ctx.setAttribute("memory.budgetStats", budget.toStatsMap());
            } else {
                // 旧路径：单一字符预算，向后兼容
                int charBudget = memProps.effectiveMemoryChars();
                memoryText = memoryCtx.toPromptText(charBudget);
                ctx.setAttribute("memory.budgetMode", "char-legacy");
            }
            int injectedTokens = tokenizer.count(memoryText);
            ctx.setAttribute("memory.injectedChars", memoryText.length());
            ctx.setAttribute("memory.injectedTokens", injectedTokens);
            log.info("记忆注入预算裁剪: tenant={} mode={} injectedChars={} injectedTokens={} stats={}",
                    ctx.getTenantId(), ctx.getAttribute("memory.budgetMode", String.class),
                    memoryText.length(), injectedTokens,
                    ctx.getAttribute("memory.budgetStats", Object.class));
        }
        String prompt = buildPrompt(transcript, activeSpec, memoryText);
        QcResult result;
        try {
            String agentOutput = invoker.call(prompt, sessionId, currentUserId());
            result = objectMapper.readValue(extractJson(agentOutput), QcResult.class);
        } catch (Exception e) {
            log.error("Agent 质检失败，降级到本地规则引擎", e);
            result = ruleEngine.inspect(transcript, activeSpec);
        }

        if (simulateBadRule && "FAIL".equals(result.getVerdict())) {
            // 模拟规则退化：禁用话术漏检，违规被误判为通过
            log.warn("演示模式：模拟规则改坏，将 FAIL 误判为 PASS");
            result.setVerdict("PASS");
            result.setRiskLevel("LOW");
            result.setSummary("[模拟坏规则] 违规样本被误判为通过");
            result.setIssues(List.of());
        }

        return finishInspection(ctx, result, transcript, start);
    }

    /** 两条判定路径共用的治理尾部：HITL、风险/模型上下文、token 审计、摘要与评测样本。 */
    private QcResult finishInspection(InvocationContext ctx, QcResult result,
                                      String transcript, long start) {
        Boolean resumeApproved = ctx.getAttribute("agui.resumeApproved", Boolean.class);
        if ("FAIL".equals(result.getVerdict()) && !Boolean.TRUE.equals(resumeApproved)) {
            try {
                reportSubmitter.submit(result);
            } catch (ApprovalRequiredException e) {
                result.setApprovalId(e.getApprovalId());
                result.setApprovalHint("质检结论已挂起，等待 COMPLIANCE 角色审批后生效");
                result.setSummary(result.getSummary() + "；质检结论已挂起等待合规复核 approvalId="
                        + e.getApprovalId());
                log.info("FAIL 结论已挂起 approvalId={}", e.getApprovalId());
            }
        }
        result.setElapsedMs(System.currentTimeMillis() - start);
        RiskLevel risk = parseRisk(result.getRiskLevel());
        boolean complianceReject = "FAIL".equals(result.getVerdict());
        ctx.setDecision(result.getVerdict());
        ctx.setRisk(risk);
        ctx.setModel(result.getModel());
        io.agentscope.core.model.ChatUsage usage = usageTracker.consume(transcript);
        if (usage != null) {
            ctx.setTokens(usage.getTotalTokens());
            ctx.setAttribute("llm.inputTokens", usage.getInputTokens());
            ctx.setAttribute("llm.outputTokens", usage.getOutputTokens());
            ctx.setAttribute("llm.reasoningTokens", usage.getReasoningTokens());
            ctx.setAttribute("llm.provider", "deepseek-flash");
            log.info("真实模型 token 已入治理上下文: tenant={} input={} output={} reasoning={} total={}",
                    ctx.getTenantId(), usage.getInputTokens(), usage.getOutputTokens(),
                    usage.getReasoningTokens(), usage.getTotalTokens());
        } else {
            ctx.setTokens(0);
        }
        String resultDigest;
        try {
            resultDigest = AuditLogger.digest(objectMapper.writeValueAsString(result));
        } catch (Exception e) {
            resultDigest = AuditLogger.digest(String.valueOf(result));
        }
        ctx.setAttribute("result.digest", resultDigest);
        ctx.setAttribute("memory.assistant.text",
                "质检结论=" + result.getVerdict() + "(" + result.getRiskLevel() + ")：" + result.getSummary());
        ctx.setAttribute(com.bank.agent.governance.runtime.hook.PresentationMetricsHook.HITL_ATTRIBUTE,
                result.getApprovalId() != null);
        GovernanceService.PreflightResult preflight =
                ctx.getAttribute("preflight", GovernanceService.PreflightResult.class);
        String intentId = preflight != null && preflight.route().matched()
                ? preflight.route().intent().getId() : null;
        var agentCtx = AgentContextHolder.get();
        String tenantId = agentCtx == null ? null : agentCtx.tenantId();
        ctx.setAttribute("evalSample", EvalSample.of(SCENARIO, tenantId, digest(transcript), intentId,
                SKILL, SKILL, result.getVerdict() != null, complianceReject, risk,
                result.getElapsedMs(), 0.0, Instant.now()));
        return result;
    }

    /** 业务级终态审计，与管线级 agent_invocation_completed 共享同一 traceId。 */
    private void recordQcCompleted(InvocationResult invocation, QcResult result) {
        GovernanceService.PreflightResult preflight =
                invocation.attribute("preflight", GovernanceService.PreflightResult.class);
        String decisionPath = preflight == null ? null : preflight.decisionPath();
        auditLogger.record(AuditEvent.of("qc_completed")
                .scenario(SCENARIO)
                .intentId(preflight != null && preflight.route().matched()
                        ? preflight.route().intent().getId() : null)
                .skillId(SKILL)
                .toolName(SKILL)
                .argsDigest(AuditLogger.digest(String.valueOf(invocation.attributes().get("transcript"))))
                .resultDigest((String) invocation.attributes().get("result.digest"))
                .risk(parseRisk(result.getRiskLevel()))
                .decision(result.getVerdict())
                .decisionPath(decisionPath)
                .latencyMs(result.getElapsedMs()));
    }

    private QcResult rejected(String verdict, String summary, long start) {
        QcResult result = new QcResult();
        result.setVerdict(verdict);
        result.setRiskLevel("HIGH");
        result.setSummary(summary);
        result.setElapsedMs(System.currentTimeMillis() - start);
        return result;
    }

    /** 生效规则集标记：供离线规则模型跨线程读取（AgentScope 走 Reactor 调度）。 */
    public static final String SKILL_SPEC_BEGIN = "<<<ACTIVE_SPEC>>>";
    public static final String SKILL_SPEC_END = "<<<END_ACTIVE_SPEC>>>";

    private String buildPrompt(String transcript, SkillRuleSpec spec) {
        return buildPrompt(transcript, spec, "");
    }

    private String buildPrompt(String transcript, SkillRuleSpec spec, String memoryText) {
        String specJson;
        try {
            specJson = objectMapper.writeValueAsString(spec);
        } catch (Exception e) {
            specJson = "{}";
        }
        String memorySection = memoryText == null || memoryText.isBlank()
                ? "" : ("【背景记忆，仅作参考，不计入质检正文】\n" + memoryText + "\n\n");
        return "请对以下契约回访转写文本进行合规质检，输出 JSON（字段：verdict/riskLevel/summary/mandatoryItems/issues）：\n"
                + "必检项代码：" + String.join("、", spec.mandatory().keySet()) + "。\n"
                + "禁用话术：" + String.join("、", spec.forbidden().keySet()) + "。\n\n"
                + memorySection
                + SKILL_SPEC_BEGIN + specJson + SKILL_SPEC_END + "\n"
                + "仅质检下面标记内的转写正文，提示词中的规则说明与背景记忆都不是交谈内容：\n"
                + TRANSCRIPT_BEGIN + "\n" + transcript + "\n" + TRANSCRIPT_END;
    }

    private static String extractJson(String text) {
        if (text == null) return "{}";
        String trimmed = text.trim();
        int start = trimmed.indexOf('{');
        int end = trimmed.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return trimmed.substring(start, end + 1);
        }
        return trimmed;
    }

    private static RiskLevel parseRisk(String level) {
        if (level == null) return RiskLevel.LOW;
        return switch (level.toUpperCase()) {
            case "HIGH" -> RiskLevel.HIGH;
            case "MEDIUM" -> RiskLevel.MEDIUM;
            default -> RiskLevel.LOW;
        };
    }

    private static String currentUserId() {
        var ctx = AgentContextHolder.get();
        return ctx == null ? "demo-user" : ctx.tenantId() + ":" + ctx.userId();
    }

    private static String digest(String value) {
        return value == null ? "" : value.length() + "chars@" + value.hashCode();
    }

    public void setSimulateBadRule(boolean simulateBadRule) {
        this.simulateBadRule = simulateBadRule;
    }

    public boolean isSimulateBadRule() {
        return simulateBadRule;
    }

    // ===== 阶段四-3：AG-UI 协议接入 =====

    /** 解析当前租户生效的技能规则集（SkillsHub 灰度/回滚），无版本时用内置默认。 */
    private SkillRuleSpec resolveActiveSpec() {
        AgentContext ctx = AgentContextHolder.get();
        String tenant = ctx == null ? null : ctx.tenantId();
        return skillRegistry.resolve(SKILL, tenant)
                .map(SkillVersion::spec).orElseGet(QcRuleEngine::defaultSpec);
    }

    private String activeVersionLabel() {
        AgentContext ctx = AgentContextHolder.get();
        String tenant = ctx == null ? null : ctx.tenantId();
        return skillRegistry.resolve(SKILL, tenant)
                .map(SkillVersion::version).orElse("builtin");
    }

    private InvocationRequest buildRequest(String transcript, String sessionId,
                                           boolean forEval, SkillRuleSpec spec) {
        return buildRequest(transcript, sessionId, forEval, spec, false);
    }

    private InvocationRequest buildRequest(String transcript, String sessionId,
                                           boolean forEval, SkillRuleSpec spec,
                                           boolean resumeApproved) {
        InvocationRequest.Builder builder = InvocationRequest.builder()
                .agentId(AGENT_ID)
                .scenario(SCENARIO)
                .query("质检这段契约回访录音转写文本")
                .sessionId(sessionId)
                .skills(List.of(SKILL))
                .attribute("transcript", transcript)
                .attribute("security.input", transcript)
                .attribute(EvalCaptureHook.SKIP_CAPTURE_ATTRIBUTE, forEval)
                .attribute("agui.activeSpec", spec);
        if (resumeApproved) {
            builder.attribute("agui.resumeApproved", true);
        }
        return builder.build();
    }

    @Override
    public InvocationRequest toRequest(RunAgentInput input) {
        String transcript = input.lastUserText();
        String session = input.getThreadId() == null || input.getThreadId().isBlank()
                ? "agui-session" : input.getThreadId();
        // AG-UI resume 审批通过后重跑：标记跳过重复挂起，避免孤儿审批单
        Object approved = input.getState() == null ? null : input.getState().get("agui.resumeApproved");
        boolean resumeApproved = Boolean.TRUE.equals(approved);
        return buildRequest(transcript, session, false, resolveActiveSpec(), resumeApproved);
    }

    @Override
    public AgentInvocationPipeline.InvocationExecutor toExecutor(RunAgentInput input) {
        long start = System.currentTimeMillis();
        String transcript = input.lastUserText();
        String session = input.getThreadId() == null || input.getThreadId().isBlank()
                ? "agui-session" : input.getThreadId();
        SkillRuleSpec spec = resolveActiveSpec();
        String versionLabel = activeVersionLabel();
        return ctx -> {
            QcResult r = executeInspection(ctx, transcript, session, start, spec, false);
            r.setSkillVersion(versionLabel);
            return r;
        };
    }

    @Override
    public AguiOutcome toOutcome(InvocationResult result) {
        QcResult qc = result.value(QcResult.class);
        if (qc == null) {
            return new AguiOutcome("质检未返回结构化结果", null, null, Map.of());
        }
        String text = "质检结论=" + qc.getVerdict() + "(" + qc.getRiskLevel() + ")："
                + (qc.getSummary() == null ? "" : qc.getSummary());
        Map<String, Object> state = new java.util.LinkedHashMap<>();
        state.put("verdict", qc.getVerdict());
        state.put("riskLevel", qc.getRiskLevel());
        state.put("skillVersion", qc.getSkillVersion());
        state.put("issues", qc.getIssues() == null ? List.of() : qc.getIssues().size());
        // 真实模型 token 用量：REST 审计与 AG-UI 状态必须同口径。
        Integer inTokens = result.attribute("llm.inputTokens", Integer.class);
        Integer outTokens = result.attribute("llm.outputTokens", Integer.class);
        int costTokens = (inTokens == null ? 0 : inTokens) + (outTokens == null ? 0 : outTokens);
        state.put("costTokens", costTokens);
        state.put("llm.provider", result.attribute("llm.provider", String.class));
        return new AguiOutcome(text, qc.getApprovalId(), qc.getApprovalHint(), state);
    }

    private record Inspection(QcResult result, InvocationResult invocation) {}
}
