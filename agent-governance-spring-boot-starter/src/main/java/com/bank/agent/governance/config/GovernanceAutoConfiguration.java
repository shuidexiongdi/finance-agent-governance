package com.bank.agent.governance.config;

import com.bank.agent.governance.GovernanceService;
import com.bank.agent.governance.acl.JdbcPermissionRepository;
import com.bank.agent.governance.acl.PermissionRepository;
import com.bank.agent.governance.acl.SkillPermissionGuard;
import com.bank.agent.governance.audit.AuditLogRepository;
import com.bank.agent.governance.audit.AuditLogger;
import com.bank.agent.governance.context.DefaultJwtTokenParser;
import com.bank.agent.governance.context.JwtTokenParser;
import com.bank.agent.governance.context.TenantContextFilter;
import com.bank.agent.governance.eval.DefaultEvalHook;
import com.bank.agent.governance.eval.EvalAdminController;
import com.bank.agent.governance.eval.EvalArtifactStore;
import com.bank.agent.governance.eval.EvalCaseExecutor;
import com.bank.agent.governance.eval.EvalGate;
import com.bank.agent.governance.eval.EvalHook;
import com.bank.agent.governance.eval.EvalRunner;
import com.bank.agent.governance.eval.GateThresholds;
import com.bank.agent.governance.eval.HumanJudger;
import com.bank.agent.governance.eval.JdbcEvalArtifactStore;
import com.bank.agent.governance.eval.Judger;
import com.bank.agent.governance.eval.LlmJudger;
import com.bank.agent.governance.eval.RuleJudger;
import com.bank.agent.governance.hitl.ApprovalController;
import com.bank.agent.governance.hitl.ApprovalService;
import com.bank.agent.governance.hitl.SensitiveOperationAspect;
import com.bank.agent.governance.intent.IntentRouter;
import com.bank.agent.governance.intent.LlmPlanner;
import com.bank.agent.governance.intent.NerExtractor;
import com.bank.agent.governance.intent.QueryRewriter;
import com.bank.agent.governance.observability.AgentHookProvider;
import com.bank.agent.governance.observability.BizLogger;
import com.bank.agent.governance.observability.BizLoggerProvider;
import com.bank.agent.governance.observability.DefaultBizLoggerProvider;
import com.bank.agent.governance.observability.DefaultHookLogFormatter;
import com.bank.agent.governance.observability.HookLogFormatter;
import com.bank.agent.governance.observability.MetricsRegistry;
import com.bank.agent.governance.observability.ObservabilityHook;
import com.bank.agent.governance.runtime.AgentInvocationPipeline;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.hook.AuditHook;
import com.bank.agent.governance.runtime.hook.EvalCaptureHook;
import com.bank.agent.governance.runtime.hook.GovernancePreflightHook;
import com.bank.agent.governance.runtime.hook.InputSecurityHook;
import com.bank.agent.governance.runtime.hook.MemoryHook;
import com.bank.agent.governance.runtime.hook.MetricsHook;
import com.bank.agent.governance.runtime.hook.LayerMetricsHook;
import com.bank.agent.governance.runtime.hook.PresentationMetricsHook;
import com.bank.agent.governance.skill.JdbcSkillArtifactStore;
import com.bank.agent.governance.skill.SkillAdminController;
import com.bank.agent.governance.skill.SkillArtifactStore;
import com.bank.agent.governance.skill.SkillRegistry;
import com.bank.agent.governance.rbac.AdminPortalController;
import com.bank.agent.governance.rbac.AdminPortIsolationFilter;
import com.bank.agent.governance.rbac.GovernanceExceptionHandler;
import com.bank.agent.governance.rbac.RbacAspect;
import com.bank.agent.governance.rbac.RbacGuard;
import com.bank.agent.governance.rbac.RbacRolePolicy;
import com.bank.agent.governance.security.ConfigBackedSecurityPolicyRepository;
import com.bank.agent.governance.security.InputSecurityFilter;
import com.bank.agent.governance.security.RegexRiskScorer;
import com.bank.agent.governance.security.RiskScorer;
import com.bank.agent.governance.security.SecurityPolicyRepository;
import com.bank.agent.governance.workspace.WorkspaceResolver;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Tracer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ResourceLoader;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Map;

/**
 * 治理层自动装配。业务方引入 starter 后，只需配置 agent.governance.* 即可。
 * 所有 Bean 均可用自定义实现覆盖（@ConditionalOnMissingBean）。
 */
@AutoConfiguration
@EnableConfigurationProperties(GovernanceProperties.class)
@ConditionalOnProperty(prefix = "agent.governance", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class GovernanceAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public JwtTokenParser jwtTokenParser(GovernanceProperties props) {
        return new DefaultJwtTokenParser(props.getAuth());
    }

    @Bean
    @ConditionalOnMissingBean
    public TenantContextFilter tenantContextFilter(GovernanceProperties props,
                                                   JwtTokenParser parser,
                                                   ObjectProvider<Tracer> tracerProvider,
                                                   MetricsRegistry metricsRegistry) {
        return new TenantContextFilter(props.getAuth(), parser, tracerProvider, metricsRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public WorkspaceResolver workspaceResolver(GovernanceProperties props) {
        return new WorkspaceResolver(props.getWorkspace());
    }

    @Bean
    @ConditionalOnMissingBean
    public ConfigVersionRegistry configVersionRegistry(GovernanceProperties props,
                                                       StringRedisTemplate redis,
                                                       RedisMessageListenerContainer container,
                                                       ObjectMapper objectMapper,
                                                       ResourceLoader resourceLoader) {
        return new ConfigVersionRegistry(props, redis, container, objectMapper, resourceLoader);
    }

    @Bean
    @ConditionalOnMissingBean
    public PermissionRepository permissionRepository(JdbcTemplate jdbc,
                                                     ConfigVersionRegistry registry) {
        return new JdbcPermissionRepository(jdbc, registry);
    }

    @Bean
    @ConditionalOnMissingBean
    public SkillPermissionGuard skillPermissionGuard(PermissionRepository repository,
                                                     MetricsRegistry metricsRegistry) {
        return new SkillPermissionGuard(repository, metricsRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public NerExtractor nerExtractor() {
        return query -> Map.of();
    }

    @Bean
    @ConditionalOnMissingBean
    public QueryRewriter queryRewriter() {
        return query -> query;
    }

    @Bean
    @ConditionalOnMissingBean
    public IntentRouter intentRouter(ConfigVersionRegistry registry,
                                     ObjectProvider<NerExtractor> nerProvider,
                                     ObjectProvider<QueryRewriter> rewriterProvider,
                                     ObjectProvider<LlmPlanner> plannerProvider,
                                     MetricsRegistry metricsRegistry) {
        return new IntentRouter(registry, nerProvider, rewriterProvider, plannerProvider, metricsRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public AuditLogRepository auditLogRepository(JdbcTemplate jdbc, GovernanceProperties props) {
        return new AuditLogRepository(jdbc, props);
    }

    @Bean
    @ConditionalOnMissingBean
    public AuditLogger auditLogger(GovernanceProperties props,
                                   AuditLogRepository repository,
                                   ObjectMapper objectMapper,
                                   ObjectProvider<com.bank.agent.governance.audit.AuditArchiveSink> archiveSink) {
        return new AuditLogger(props, repository, objectMapper, archiveSink.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public ApprovalService approvalService(GovernanceProperties props,
                                           StringRedisTemplate redis,
                                           ObjectMapper objectMapper,
                                           AuditLogger auditLogger,
                                           ObjectProvider<com.bank.agent.governance.tenant.TenantScopedStringRedisTemplate> scopedProvider,
                                           ObjectProvider<RbacRolePolicy> rbacPolicyProvider) {
        return new ApprovalService(props, redis, objectMapper, auditLogger,
                scopedProvider, rbacPolicyProvider.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public SensitiveOperationAspect sensitiveOperationAspect(ApprovalService approvalService,
                                                             ObjectMapper objectMapper) {
        return new SensitiveOperationAspect(approvalService, objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public EvalHook evalHook(GovernanceProperties props, JdbcTemplate jdbc,
                             ObjectMapper objectMapper) {
        return new DefaultEvalHook(props, jdbc, objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public GovernanceService governanceService(IntentRouter intentRouter,
                                               SkillPermissionGuard permissionGuard,
                                               WorkspaceResolver workspaceResolver,
                                               AuditLogger auditLogger,
                                               EvalHook evalHook,
                                               ConfigVersionRegistry configRegistry) {
        return new GovernanceService(intentRouter, permissionGuard, workspaceResolver,
                auditLogger, evalHook, configRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public ApprovalController approvalController(ApprovalService approvalService) {
        return new ApprovalController(approvalService);
    }

    @Bean
    @ConditionalOnMissingBean
    public ConfigAdminController configAdminController(ConfigVersionRegistry registry) {
        return new ConfigAdminController(registry);
    }

    // ===== 阶段四-1：SkillsHub 技能远程版本 / 灰度 / 回滚 =====

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.skill-hub", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public SkillArtifactStore skillArtifactStore(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                                 GovernanceProperties props) {
        return new JdbcSkillArtifactStore(jdbc, objectMapper,
                props.getSkillHub().getVersionTable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.skill-hub", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public SkillRegistry skillRegistry(SkillArtifactStore store,
                                       StringRedisTemplate redis,
                                       RedisMessageListenerContainer container,
                                       ObjectMapper objectMapper,
                                       GovernanceProperties props) {
        return new SkillRegistry(store, redis, container, objectMapper, props.getSkillHub());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.skill-hub", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public SkillAdminController skillAdminController(SkillRegistry registry) {
        return new SkillAdminController(registry);
    }

    // ===== 阶段四-4：独立管理端口 + RBAC 运营平台 =====

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.rbac", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public RbacRolePolicy rbacRolePolicy(GovernanceProperties props) {
        return new RbacRolePolicy(props.getRbac());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.rbac", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public RbacGuard rbacGuard(RbacRolePolicy policy, AuditLogger auditLogger) {
        return new RbacGuard(policy, auditLogger);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.rbac", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public RbacAspect rbacAspect(RbacGuard guard) {
        return new RbacAspect(guard);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.rbac", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public AdminPortIsolationFilter adminPortIsolationFilter(GovernanceProperties props) {
        return new AdminPortIsolationFilter(props.getRbac());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.rbac", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public GovernanceExceptionHandler governanceExceptionHandler() {
        return new GovernanceExceptionHandler();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.rbac", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public AdminPortalController adminPortalController(GovernanceProperties props,
                                                       JdbcTemplate jdbc,
                                                       ConfigVersionRegistry configRegistry,
                                                       SkillRegistry skillRegistry,
                                                       EvalArtifactStore evalStore,
                                                       EvalRunner evalRunner,
                                                       EvalGate evalGate,
                                                       ApprovalService approvalService,
                                                       RbacGuard guard,
                                                       AuditLogger auditLogger) {
        return new AdminPortalController(props, jdbc, configRegistry, skillRegistry,
                evalStore, evalRunner, evalGate, approvalService, guard, auditLogger);
    }

    // ===== 阶段四-3：AG-UI 协议网关（HTTP + SSE） =====

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.ag-ui", name = "enabled", havingValue = "true")
    public com.bank.agent.governance.agui.AguiRunner aguiRunner(
            AgentInvocationPipeline pipeline,
            com.bank.agent.governance.agui.AguiAdapter adapter,
            GovernanceProperties props,
            org.springframework.beans.factory.ObjectProvider<ApprovalService> approvalService) {
        return new com.bank.agent.governance.agui.AguiRunner(
                pipeline, adapter, props.getAgUi().getChunkSize(),
                props.getAgUi().getChunkDelayMs(), approvalService.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.ag-ui", name = "enabled", havingValue = "true")
    public com.bank.agent.governance.agui.AguiController aguiController(
            com.bank.agent.governance.agui.AguiRunner runner, ObjectMapper objectMapper) {
        return new com.bank.agent.governance.agui.AguiController(runner, objectMapper);
    }

    // ===== 阶段一：输入安全 =====

    @Bean
    @ConditionalOnMissingBean
    public RiskScorer riskScorer() {
        return new RegexRiskScorer();
    }

    @Bean
    @ConditionalOnMissingBean
    public SecurityPolicyRepository securityPolicyRepository(ConfigVersionRegistry registry,
                                                             GovernanceProperties props,
                                                             ObjectMapper objectMapper) {
        return new ConfigBackedSecurityPolicyRepository(registry, props, objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public InputSecurityFilter inputSecurityFilter(SecurityPolicyRepository repository,
                                                   RiskScorer scorer,
                                                   AuditLogger auditLogger) {
        return new InputSecurityFilter(repository, scorer, auditLogger);
    }

    // ===== 阶段一：可观测性 =====

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.observability", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public BizLoggerProvider defaultBizLoggerProvider(GovernanceProperties props,
                                                      ObjectMapper objectMapper) {
        return new DefaultBizLoggerProvider(props.getObservability().getBizLoggerName(),
                props.getObservability().getJsonLoggerName(), objectMapper);
    }

    @Bean
    @ConditionalOnMissingBean
    public BizLogger bizLogger(ObjectProvider<BizLoggerProvider> providers) {
        return new BizLogger(providers.orderedStream().toList());
    }

    @Bean
    @ConditionalOnMissingBean
    public MetricsRegistry metricsRegistry(ObjectProvider<MeterRegistry> meterRegistryProvider,
                                           GovernanceProperties props) {
        return new MetricsRegistry(meterRegistryProvider,
                props.getObservability().getMetricPrefix(),
                props.getObservability().isMetricsEnabled());
    }

    @Bean
    @ConditionalOnMissingBean
    public HookLogFormatter defaultHookLogFormatter() {
        return new DefaultHookLogFormatter();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.observability", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public ObservabilityHook observabilityHook(BizLogger bizLogger,
                                               ObjectProvider<HookLogFormatter> formatters) {
        List<HookLogFormatter> list = formatters.orderedStream().toList();
        return new ObservabilityHook(bizLogger,
                list.isEmpty() ? List.of(new DefaultHookLogFormatter()) : list);
    }

    // ===== 阶段一：统一执行管线与 Hook =====

    @Bean
    @ConditionalOnMissingBean
    public InputSecurityHook inputSecurityHook(InputSecurityFilter filter, GovernanceProperties props) {
        return new InputSecurityHook(filter, props);
    }

    @Bean
    @ConditionalOnMissingBean
    public GovernancePreflightHook governancePreflightHook(GovernanceService governance) {
        return new GovernancePreflightHook(governance);
    }

    @Bean
    @ConditionalOnMissingBean
    public EvalCaptureHook evalCaptureHook(EvalHook evalHook) {
        return new EvalCaptureHook(evalHook);
    }

    @Bean
    @ConditionalOnMissingBean
    public MetricsHook metricsHook(MetricsRegistry metricsRegistry) {
        return new MetricsHook(metricsRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public LayerMetricsHook layerMetricsHook(MetricsRegistry metricsRegistry) {
        return new LayerMetricsHook(metricsRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public PresentationMetricsHook presentationMetricsHook(MetricsRegistry metricsRegistry) {
        return new PresentationMetricsHook(metricsRegistry);
    }

    @Bean
    @ConditionalOnMissingBean
    public AuditHook auditHook(AuditLogger auditLogger) {
        return new AuditHook(auditLogger);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.memory", name = "enabled", havingValue = "true")
    public com.bank.agent.governance.memory.MemoryStore memoryStore(
            StringRedisTemplate redis, JdbcTemplate jdbc,
            ObjectMapper objectMapper, GovernanceProperties props) {
        GovernanceProperties.Memory m = props.getMemory();
        return new com.bank.agent.governance.memory.DefaultMemoryStore(
                redis, jdbc, objectMapper, m.getKeyPrefix(),
                java.time.Duration.ofSeconds(m.getStmTtlSeconds()));
    }

    @Bean
    @ConditionalOnMissingBean
    public com.bank.agent.governance.memory.Tokenizer memoryTokenizer() {
        return new com.bank.agent.governance.memory.EstimatingTokenizer();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.memory", name = "enabled", havingValue = "true")
    public com.bank.agent.governance.memory.MemoryService memoryService(
            com.bank.agent.governance.memory.MemoryStore store,
            BizLogger bizLogger, GovernanceProperties props,
            com.bank.agent.governance.memory.Tokenizer tokenizer) {
        return new com.bank.agent.governance.memory.MemoryService(
                store, props.getMemory(), bizLogger, null, tokenizer);
    }

    @Bean
    @ConditionalOnMissingBean
    public MemoryHook memoryHook(BizLogger bizLogger, MetricsRegistry metricsRegistry,
                                 ObjectProvider<com.bank.agent.governance.memory.MemoryService> memoryService) {
        return new MemoryHook(bizLogger, metricsRegistry, memoryService.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    public AgentInvocationPipeline agentInvocationPipeline(List<InvocationHook> hooks,
                                                           ObjectProvider<AgentHookProvider> hookProviders,
                                                           GovernanceProperties props) {
        return new AgentInvocationPipeline(hooks, hookProviders, props);
    }

    // ===== 阶段二：评测闭环 =====

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public EvalArtifactStore evalArtifactStore(JdbcTemplate jdbc, ObjectMapper objectMapper,
                                               GovernanceProperties props) {
        var p = props.getEvalPlatform();
        return new JdbcEvalArtifactStore(jdbc, objectMapper,
                p.getSetTable(), p.getReportTable(), p.getGateTable());
    }

    @Bean
    @ConditionalOnMissingBean(name = "ruleJudger")
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public Judger ruleJudger() {
        return new RuleJudger();
    }

    @Bean
    @ConditionalOnMissingBean(name = "humanJudger")
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public Judger humanJudger() {
        return new HumanJudger();
    }

    @Bean
    @ConditionalOnMissingBean(name = "llmJudger")
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform.llm-judger", name = "enabled",
            havingValue = "true")
    public Judger llmJudger(GovernanceProperties props,
                            ObjectProvider<LlmJudger.Client> clientProvider) {
        return new LlmJudger(clientProvider.getIfAvailable(), props.getEvalPlatform().getLlmMaxChars());
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public EvalRunner evalRunner(ObjectProvider<EvalCaseExecutor> executorProvider,
                                 List<Judger> judgers,
                                 ObjectProvider<EvalHook> evalHookProvider) {
        return new EvalRunner(executorProvider, judgers, evalHookProvider);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public EvalGate evalGate(GovernanceProperties props) {
        var p = props.getEvalPlatform();
        return new EvalGate(new GateThresholds(p.getMinAccuracy(), p.getMaxFalsePositiveRate(),
                p.getMaxFalseNegativeRate(), p.getMaxP95LatencyMs(), p.getMaxHitlRate(), p.getMinCases()));
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "agent.governance.eval-platform", name = "enabled",
            havingValue = "true", matchIfMissing = true)
    public EvalAdminController evalAdminController(EvalArtifactStore store, EvalRunner runner,
                                                   EvalGate gate, List<Judger> judgers) {
        return new EvalAdminController(store, runner, gate, judgers);
    }
}
