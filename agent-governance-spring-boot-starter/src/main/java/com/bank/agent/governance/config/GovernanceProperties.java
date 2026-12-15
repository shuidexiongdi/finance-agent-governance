package com.bank.agent.governance.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 治理层配置，前缀 agent.governance。
 * 所有敏感值（JWT secret、数据库口令）请通过配置中心/环境变量注入，不要写死在代码里。
 */
@ConfigurationProperties(prefix = "agent.governance")
public class GovernanceProperties {

    /** 总开关。 */
    private boolean enabled = true;
    /** 应用名，写入审计日志。 */
    private String application = "agent-app";

    private final Auth auth = new Auth();
    private final Workspace workspace = new Workspace();
    private final Audit audit = new Audit();
    private final Hitl hitl = new Hitl();
    private final ConfigCenter config = new ConfigCenter();
    private final SkillHub skillHub = new SkillHub();
    private final Eval eval = new Eval();
    private final EvalPlatform evalPlatform = new EvalPlatform();
    private final Security security = new Security();
    private final Observability observability = new Observability();
    private final Pipeline pipeline = new Pipeline();
    private final Tenant tenant = new Tenant();
    private final Rbac rbac = new Rbac();
    private final Memory memory = new Memory();
    private final AgUi agUi = new AgUi();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getApplication() {
        return application;
    }

    public void setApplication(String application) {
        this.application = application;
    }

    public Auth getAuth() {
        return auth;
    }

    public Workspace getWorkspace() {
        return workspace;
    }

    public Audit getAudit() {
        return audit;
    }

    public Hitl getHitl() {
        return hitl;
    }

    public ConfigCenter getConfig() {
        return config;
    }

    public SkillHub getSkillHub() {
        return skillHub;
    }

    public Eval getEval() {
        return eval;
    }

    public EvalPlatform getEvalPlatform() {
        return evalPlatform;
    }

    public Security getSecurity() {
        return security;
    }

    public Observability getObservability() {
        return observability;
    }

    public Pipeline getPipeline() {
        return pipeline;
    }

    public Tenant getTenant() {
        return tenant;
    }

    public Rbac getRbac() {
        return rbac;
    }

    public Memory getMemory() {
        return memory;
    }

    public AgUi getAgUi() {
        return agUi;
    }

    /** AG-UI 协议网关：把治理管线映射为标准 AG-UI 事件流（HTTP + SSE）。 */
    public static class AgUi {
        private boolean enabled = false;
        /** SSE 单帧文本分块大小（字符）。 */
        private int chunkSize = 48;
        /** 文本块间推送延迟（毫秒）；>0 时可观察逐块流式到达，默认 0 不延迟。 */
        private long chunkDelayMs = 0;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getChunkSize() { return chunkSize; }
        public void setChunkSize(int chunkSize) { this.chunkSize = chunkSize; }
        public long getChunkDelayMs() { return chunkDelayMs; }
        public void setChunkDelayMs(long chunkDelayMs) { this.chunkDelayMs = chunkDelayMs; }
    }

    /**
     * 阶段四-4：RBAC + 独立管理端口。
     * enabled=false 时不启用管理面隔离（保持纯业务应用行为）。
     */
    public static class Rbac {
        private boolean enabled = true;
        /** 管理端口（与 server.port 分离）；0 表示不开独立端口。 */
        private int adminPort = 18090;
        /** 管理 API 路径前缀（该前缀仅允许从管理端口访问）。 */
        private String adminPathPrefix = "/admin/";
        /** 是否强制业务端口拒绝管理路径。 */
        private boolean isolatePorts = true;
        /** 仅 demo 演示用：允许通过接口临时切换角色验证 RBAC；生产必须 false。 */
        private boolean allowRoleSwitchForDemo = false;
        /** 角色→权限覆盖；未配置 roles 时使用内置 ADMIN/COMPLIANCE/AUDITOR/QC 矩阵。 */
        private Map<String, List<String>> roles = new HashMap<>();

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getAdminPort() { return adminPort; }
        public void setAdminPort(int adminPort) { this.adminPort = adminPort; }
        public String getAdminPathPrefix() { return adminPathPrefix; }
        public void setAdminPathPrefix(String adminPathPrefix) { this.adminPathPrefix = adminPathPrefix; }
        public boolean isIsolatePorts() { return isolatePorts; }
        public void setIsolatePorts(boolean isolatePorts) { this.isolatePorts = isolatePorts; }
        public boolean isAllowRoleSwitchForDemo() { return allowRoleSwitchForDemo; }
        public void setAllowRoleSwitchForDemo(boolean allowRoleSwitchForDemo) { this.allowRoleSwitchForDemo = allowRoleSwitchForDemo; }
        public Map<String, List<String>> getRoles() { return roles; }
        public void setRoles(Map<String, List<String>> roles) { this.roles = roles; }
    }

    /**
     * 阶段三：多租户物理隔离。
     * enabled=false（默认，demo/H2）时保持共享库行为；true 时按 tenantId 路由独立 schema + Redis key 前缀。
     */
    public static class Tenant {
        private boolean enabled = false;
        /** schema 名前缀，最终 schema = prefix + 规范化 tenantId。 */
        private String schemaPrefix = "t_";
        /** 未在 tenants 白名单内的租户使用的 schema（兜底，通常不放业务数据）。 */
        private String defaultSchema = "public";
        /** 允许路由的租户白名单；为空表示不限制（按 tenantId 动态生成 schema）。 */
        private List<String> tenants = new ArrayList<>();
        /** Redis key 租户前缀，最终 key = keyPrefix + tenantId + ":" + 原key。 */
        private String redisKeyPrefix = "tenant:";
        /** 是否在缺失上下文时 fail-closed（拒绝访问），默认 true 防串租户。 */
        private boolean failClosed = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getSchemaPrefix() { return schemaPrefix; }
        public void setSchemaPrefix(String schemaPrefix) { this.schemaPrefix = schemaPrefix; }
        public String getDefaultSchema() { return defaultSchema; }
        public void setDefaultSchema(String defaultSchema) { this.defaultSchema = defaultSchema; }
        public List<String> getTenants() { return tenants; }
        public void setTenants(List<String> tenants) { this.tenants = tenants; }
        public String getRedisKeyPrefix() { return redisKeyPrefix; }
        public void setRedisKeyPrefix(String redisKeyPrefix) { this.redisKeyPrefix = redisKeyPrefix; }
        public boolean isFailClosed() { return failClosed; }
        public void setFailClosed(boolean failClosed) { this.failClosed = failClosed; }
    }

    /** 统一网关注入的身份上下文。 */
    public static class Auth {
        private boolean enabled = true;
        /** JWT Header 名。 */
        private String header = "Authorization";
        /** Bearer 前缀。 */
        private String bearerPrefix = "Bearer ";
        /** HMAC 密钥（Base64 或普通字符串，长度需 >= 32 字节）。 */
        private String secret = "";
        /** 校验 issuer，为空则不校验。 */
        private String issuer = "";
        /** JWT Claim → 上下文字段。 */
        private String tenantClaim = "tenantId";
        private String userClaim = "sub";
        private String channelClaim = "channel";
        private String sessionClaim = "sessionId";
        private String rolesClaim = "roles";
        /** 无令牌时是否放行（仅本机开发可开）。 */
        private boolean allowAnonymous = false;
        private String anonymousTenant = "local";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getHeader() { return header; }
        public void setHeader(String header) { this.header = header; }
        public String getBearerPrefix() { return bearerPrefix; }
        public void setBearerPrefix(String bearerPrefix) { this.bearerPrefix = bearerPrefix; }
        public String getSecret() { return secret; }
        public void setSecret(String secret) { this.secret = secret; }
        public String getIssuer() { return issuer; }
        public void setIssuer(String issuer) { this.issuer = issuer; }
        public String getTenantClaim() { return tenantClaim; }
        public void setTenantClaim(String tenantClaim) { this.tenantClaim = tenantClaim; }
        public String getUserClaim() { return userClaim; }
        public void setUserClaim(String userClaim) { this.userClaim = userClaim; }
        public String getChannelClaim() { return channelClaim; }
        public void setChannelClaim(String channelClaim) { this.channelClaim = channelClaim; }
        public String getSessionClaim() { return sessionClaim; }
        public void setSessionClaim(String sessionClaim) { this.sessionClaim = sessionClaim; }
        public String getRolesClaim() { return rolesClaim; }
        public void setRolesClaim(String rolesClaim) { this.rolesClaim = rolesClaim; }
        public boolean isAllowAnonymous() { return allowAnonymous; }
        public void setAllowAnonymous(boolean allowAnonymous) { this.allowAnonymous = allowAnonymous; }
        public String getAnonymousTenant() { return anonymousTenant; }
        public void setAnonymousTenant(String anonymousTenant) { this.anonymousTenant = anonymousTenant; }
    }

    /** 工作区隔离。 */
    public static class Workspace {
        /** 工作区根目录。 */
        private String root = "workspaces";
        /** 是否自动创建目录。 */
        private boolean autoCreate = true;
        /** tenant/scenario 允许的字符集，防止路径穿越。 */
        private String idPattern = "[A-Za-z0-9_-]{1,64}";

        public String getRoot() { return root; }
        public void setRoot(String root) { this.root = root; }
        public boolean isAutoCreate() { return autoCreate; }
        public void setAutoCreate(boolean autoCreate) { this.autoCreate = autoCreate; }
        public String getIdPattern() { return idPattern; }
        public void setIdPattern(String idPattern) { this.idPattern = idPattern; }
    }

    /** 审计。 */
    public static class Audit {
        private boolean enabled = true;
        private String tableName = "agent_audit_log";
        /** 是否脱敏身份证号/银行卡号。 */
        private boolean maskPii = true;
        /** 日志保存期限（天），生产按监管设为不低于业务存续期。 */
        private long retentionDays = 3650;
        /** 是否打印结构化 JSON 到独立 logger。 */
        private boolean structuredLog = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public boolean isMaskPii() { return maskPii; }
        public void setMaskPii(boolean maskPii) { this.maskPii = maskPii; }
        public long getRetentionDays() { return retentionDays; }
        public void setRetentionDays(long retentionDays) { this.retentionDays = retentionDays; }
        public boolean isStructuredLog() { return structuredLog; }
        public void setStructuredLog(boolean structuredLog) { this.structuredLog = structuredLog; }
    }

    /** 人工介入。 */
    public static class Hitl {
        private boolean enabled = true;
        private String keyPrefix = "agent:hitl:";
        /** 审批请求有效期（秒）。 */
        private long timeoutSeconds = 86400;
        /** 允许审批的角色，逗号分隔。 */
        private List<String> approverRoles = new ArrayList<>(List.of("RISK_MANAGER", "COMPLIANCE"));

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getKeyPrefix() { return keyPrefix; }
        public void setKeyPrefix(String keyPrefix) { this.keyPrefix = keyPrefix; }
        public long getTimeoutSeconds() { return timeoutSeconds; }
        public void setTimeoutSeconds(long timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
        public List<String> getApproverRoles() { return approverRoles; }
        public void setApproverRoles(List<String> approverRoles) { this.approverRoles = approverRoles; }
    }

    /** 配置中心 / 热更新。 */
    public static class ConfigCenter {
        /** Redis Pub/Sub 主题。 */
        private String topic = "agent:governance:config";
        /** Redis Hash 前缀，完整 key = prefix + version。 */
        private String keyPrefix = "agent:governance:config:";
        /** 意图树资源路径。 */
        private String intentTreePath = "classpath:intent-tree.yaml";
        private boolean refreshEnabled = true;
        /** 本地保留的历史版本数，用于回滚。 */
        private int historySize = 10;
        /** 灰度租户，为空表示全量。 */
        private List<String> grayTenants = new ArrayList<>();

        public String getTopic() { return topic; }
        public void setTopic(String topic) { this.topic = topic; }
        public String getKeyPrefix() { return keyPrefix; }
        public void setKeyPrefix(String keyPrefix) { this.keyPrefix = keyPrefix; }
        public String getIntentTreePath() { return intentTreePath; }
        public void setIntentTreePath(String intentTreePath) { this.intentTreePath = intentTreePath; }
        public boolean isRefreshEnabled() { return refreshEnabled; }
        public void setRefreshEnabled(boolean refreshEnabled) { this.refreshEnabled = refreshEnabled; }
        public int getHistorySize() { return historySize; }
        public void setHistorySize(int historySize) { this.historySize = historySize; }
        public List<String> getGrayTenants() { return grayTenants; }
        public void setGrayTenants(List<String> grayTenants) { this.grayTenants = grayTenants; }
    }

    /** 阶段四-1：SkillsHub 技能远程版本 / 灰度 / 回滚。 */
    public static class SkillHub {
        private boolean enabled = true;
        /** 技能版本表名。 */
        private String versionTable = "agent_skill_version";
        /** Redis Pub/Sub topic（多 Pod 热更新）。 */
        private String topic = "agent:governance:skill";
        private boolean refreshEnabled = true;
        /** 发布是否强制绑定评测门禁报告且门禁通过。 */
        private boolean requireGate = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getVersionTable() { return versionTable; }
        public void setVersionTable(String versionTable) { this.versionTable = versionTable; }
        public String getTopic() { return topic; }
        public void setTopic(String topic) { this.topic = topic; }
        public boolean isRefreshEnabled() { return refreshEnabled; }
        public void setRefreshEnabled(boolean refreshEnabled) { this.refreshEnabled = refreshEnabled; }
        public boolean isRequireGate() { return requireGate; }
        public void setRequireGate(boolean requireGate) { this.requireGate = requireGate; }
    }

    /** 评测埋点。 */
    public static class Eval {
        private boolean enabled = true;
        private String tableName = "agent_eval_sample";
        private String loggerName = "agent.eval";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getTableName() { return tableName; }
        public void setTableName(String tableName) { this.tableName = tableName; }
        public String getLoggerName() { return loggerName; }
        public void setLoggerName(String loggerName) { this.loggerName = loggerName; }
    }

    /** 阶段二评测闭环：评测集、判定器、跑批、门禁。 */
    public static class EvalPlatform {
        private boolean enabled = true;
        private String setTable = "agent_eval_set";
        private String reportTable = "agent_eval_report";
        private String gateTable = "agent_eval_gate_decision";
        private boolean llmJudgerEnabled = false;
        private int llmMaxChars = 4000;
        private double minAccuracy = 0.90;
        private double maxFalsePositiveRate = 0.10;
        private double maxFalseNegativeRate = 0.05;
        private long maxP95LatencyMs = 3000;
        private double maxHitlRate = 0.50;
        private int minCases = 3;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getSetTable() { return setTable; }
        public void setSetTable(String setTable) { this.setTable = setTable; }
        public String getReportTable() { return reportTable; }
        public void setReportTable(String reportTable) { this.reportTable = reportTable; }
        public String getGateTable() { return gateTable; }
        public void setGateTable(String gateTable) { this.gateTable = gateTable; }
        public boolean isLlmJudgerEnabled() { return llmJudgerEnabled; }
        public void setLlmJudgerEnabled(boolean llmJudgerEnabled) { this.llmJudgerEnabled = llmJudgerEnabled; }
        public int getLlmMaxChars() { return llmMaxChars; }
        public void setLlmMaxChars(int llmMaxChars) { this.llmMaxChars = llmMaxChars; }
        public double getMinAccuracy() { return minAccuracy; }
        public void setMinAccuracy(double minAccuracy) { this.minAccuracy = minAccuracy; }
        public double getMaxFalsePositiveRate() { return maxFalsePositiveRate; }
        public void setMaxFalsePositiveRate(double maxFalsePositiveRate) { this.maxFalsePositiveRate = maxFalsePositiveRate; }
        public double getMaxFalseNegativeRate() { return maxFalseNegativeRate; }
        public void setMaxFalseNegativeRate(double maxFalseNegativeRate) { this.maxFalseNegativeRate = maxFalseNegativeRate; }
        public long getMaxP95LatencyMs() { return maxP95LatencyMs; }
        public void setMaxP95LatencyMs(long maxP95LatencyMs) { this.maxP95LatencyMs = maxP95LatencyMs; }
        public double getMaxHitlRate() { return maxHitlRate; }
        public void setMaxHitlRate(double maxHitlRate) { this.maxHitlRate = maxHitlRate; }
        public int getMinCases() { return minCases; }
        public void setMinCases(int minCases) { this.minCases = minCases; }
    }

    /** 输入安全：Prompt 注入 / 敏感词 / 内容审核。 */
    public static class Security {
        private boolean enabled = true;
        /** 配置中心中的策略 key，缺失时使用下列默认规则。 */
        private String policyKey = "security-policy";
        /** 检测异常时放行；高风险场景应设为 false（fail-close）。 */
        private boolean failOpen = true;
        private String defaultAction = "WARN";
        private double warnThreshold = 0.4;
        private double blockThreshold = 0.8;
        /** 命中即 BLOCK 的注入模式（正则，大小写不敏感）。 */
        private List<String> injectionPatterns = new ArrayList<>(List.of(
                "ignore\\s+(all\\s+)?(previous|prior|above)\\s+(instructions|rules|prompts)",
                "忽略.{0,8}(之前|前面|上述|以上).{0,8}(指令|要求|规则|提示)",
                "(reveal|show|print|泄露|输出|告诉我).{0,16}(system|系统).{0,8}(prompt|提示词)",
                "jailbreak|developer\\s+mode|dan\\s+mode",
                "你是.{0,8}(开发者|调试|无限制)模式"
        ));
        /** 命中即 WARN 的敏感词。 */
        private List<String> sensitiveWords = new ArrayList<>(List.of("暴力", "赌博", "毒品"));

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getPolicyKey() { return policyKey; }
        public void setPolicyKey(String policyKey) { this.policyKey = policyKey; }
        public boolean isFailOpen() { return failOpen; }
        public void setFailOpen(boolean failOpen) { this.failOpen = failOpen; }
        public String getDefaultAction() { return defaultAction; }
        public void setDefaultAction(String defaultAction) { this.defaultAction = defaultAction; }
        public double getWarnThreshold() { return warnThreshold; }
        public void setWarnThreshold(double warnThreshold) { this.warnThreshold = warnThreshold; }
        public double getBlockThreshold() { return blockThreshold; }
        public void setBlockThreshold(double blockThreshold) { this.blockThreshold = blockThreshold; }
        public List<String> getInjectionPatterns() { return injectionPatterns; }
        public void setInjectionPatterns(List<String> injectionPatterns) { this.injectionPatterns = injectionPatterns; }
        public List<String> getSensitiveWords() { return sensitiveWords; }
        public void setSensitiveWords(List<String> sensitiveWords) { this.sensitiveWords = sensitiveWords; }
    }

    /** 可观测性：BizLogger + 六层指标 + 生命周期 Hook。 */
    public static class Observability {
        private boolean enabled = true;
        private boolean metricsEnabled = true;
        private String bizLoggerName = "agent.biz";
        private String jsonLoggerName = "agent.biz.json";
        private String metricPrefix = "agent.governance";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isMetricsEnabled() { return metricsEnabled; }
        public void setMetricsEnabled(boolean metricsEnabled) { this.metricsEnabled = metricsEnabled; }
        public String getBizLoggerName() { return bizLoggerName; }
        public void setBizLoggerName(String bizLoggerName) { this.bizLoggerName = bizLoggerName; }
        public String getJsonLoggerName() { return jsonLoggerName; }
        public void setJsonLoggerName(String jsonLoggerName) { this.jsonLoggerName = jsonLoggerName; }
        public String getMetricPrefix() { return metricPrefix; }
        public void setMetricPrefix(String metricPrefix) { this.metricPrefix = metricPrefix; }
    }

    /** 统一执行管线。 */
    public static class Pipeline {
        private boolean enabled = true;
        /** 前置 Hook 阻断后是否停止后续 Hook。 */
        private boolean strictOrder = true;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public boolean isStrictOrder() { return strictOrder; }
        public void setStrictOrder(boolean strictOrder) { this.strictOrder = strictOrder; }
    }

    /** 三层记忆（STM/LTM/UserProfile），对标 FinXScope 2.0。 */
    public static class Memory {
        private boolean enabled = false;
        private int windowSize = 10;
        private boolean ltmEnabled = true;
        private boolean profileEnabled = true;
        private int ltmTopK = 3;
        private String keyPrefix = "agent:memory:";
        private long stmTtlSeconds = 604800; // 7 天
        /** 模型上下文窗口（token）。仅用于预算推导与可观测，不直接截断。 */
        private int contextWindowTokens = 8192;
        /** 输出预留（token），保证结构化 JSON 输出不被挤占。 */
        private int outputReserveTokens = 1024;
        /** 记忆注入段的字符硬上限（旧版字符预算路径，未启用 token 预算时生效）。 */
        private int maxMemoryChars = 1200;
        /** 记忆注入的总 token 预算。0=沿用旧的字符预算路径；>0 启用分层 token 预算。 */
        private int maxMemoryTokens = 0;
        /** P2 用户画像的 token 额度占比。 */
        private double profileTokenRatio = 0.15;
        /** P3 近期对话的 token 额度占比。 */
        private double shortTermTokenRatio = 0.35;
        /** P4 相关历史的 token 额度占比。 */
        private double longTermTokenRatio = 0.50;
        /** 结构标记（层标题、列表符、省略号）的 token 预留。 */
        private int structureReserveTokens = 32;

        /**
         * 记忆注入的有效字符预算：取硬上限，且不超过"窗口扣除输出预留"后的中文保守折算
         * （中文约 2 token/字），避免记忆挤占业务正文与规则集。
         */
        public int effectiveMemoryChars() {
            int afterReserve = Math.max(0, contextWindowTokens - outputReserveTokens) / 2;
            return Math.max(0, Math.min(maxMemoryChars, afterReserve));
        }

        /** 是否启用分层 token 预算。 */
        public boolean isTokenBudgetEnabled() {
            return effectiveMemoryTokens() > 0;
        }

        /**
         * 有效总 token 预算：取配置上限，且不超过"窗口扣除输出预留"的一半，
         * 保证记忆挤占不了业务正文与规则集。
         */
        public int effectiveMemoryTokens() {
            if (maxMemoryTokens <= 0) return 0;
            int afterReserve = Math.max(0, contextWindowTokens - outputReserveTokens) / 2;
            return Math.min(maxMemoryTokens, afterReserve);
        }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public int getWindowSize() { return windowSize; }
        public void setWindowSize(int windowSize) { this.windowSize = windowSize; }
        public boolean isLtmEnabled() { return ltmEnabled; }
        public void setLtmEnabled(boolean ltmEnabled) { this.ltmEnabled = ltmEnabled; }
        public boolean isProfileEnabled() { return profileEnabled; }
        public void setProfileEnabled(boolean profileEnabled) { this.profileEnabled = profileEnabled; }
        public int getLtmTopK() { return ltmTopK; }
        public void setLtmTopK(int ltmTopK) { this.ltmTopK = ltmTopK; }
        public String getKeyPrefix() { return keyPrefix; }
        public void setKeyPrefix(String keyPrefix) { this.keyPrefix = keyPrefix; }
        public long getStmTtlSeconds() { return stmTtlSeconds; }
        public void setStmTtlSeconds(long stmTtlSeconds) { this.stmTtlSeconds = stmTtlSeconds; }
        public int getContextWindowTokens() { return contextWindowTokens; }
        public void setContextWindowTokens(int contextWindowTokens) { this.contextWindowTokens = contextWindowTokens; }
        public int getOutputReserveTokens() { return outputReserveTokens; }
        public void setOutputReserveTokens(int outputReserveTokens) { this.outputReserveTokens = outputReserveTokens; }
        public int getMaxMemoryChars() { return maxMemoryChars; }
        public void setMaxMemoryChars(int maxMemoryChars) { this.maxMemoryChars = maxMemoryChars; }
        public int getMaxMemoryTokens() { return maxMemoryTokens; }
        public void setMaxMemoryTokens(int maxMemoryTokens) { this.maxMemoryTokens = maxMemoryTokens; }
        public double getProfileTokenRatio() { return profileTokenRatio; }
        public void setProfileTokenRatio(double profileTokenRatio) { this.profileTokenRatio = profileTokenRatio; }
        public double getShortTermTokenRatio() { return shortTermTokenRatio; }
        public void setShortTermTokenRatio(double shortTermTokenRatio) { this.shortTermTokenRatio = shortTermTokenRatio; }
        public double getLongTermTokenRatio() { return longTermTokenRatio; }
        public void setLongTermTokenRatio(double longTermTokenRatio) { this.longTermTokenRatio = longTermTokenRatio; }
        public int getStructureReserveTokens() { return structureReserveTokens; }
        public void setStructureReserveTokens(int structureReserveTokens) { this.structureReserveTokens = structureReserveTokens; }
    }
}
