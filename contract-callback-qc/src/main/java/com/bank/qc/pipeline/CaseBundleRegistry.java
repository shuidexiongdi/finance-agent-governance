package com.bank.qc.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 案例包注册表：解除「只能质检内置单案例」的硬编码。
 *
 * <p>从 classpath 的 case/bundles/*.json 加载任意数量的 CaseBundle，按 caseId 索引。
 * 未指定 caseId 时按 CaseBindingGate 的匹配数自动选择最匹配的案例；仍不匹配时按
 * 调用方选择的模式决定 fail-closed（STRICT）还是降级诊断（DIAGNOSTIC），
 * 后者只跑不依赖系统数据的 L4a 红线层，其余规则转人工，绝不冒充 PASS。</p>
 */
@Component
public class CaseBundleRegistry {

    private static final Logger log = LoggerFactory.getLogger(CaseBundleRegistry.class);
    private static final String PATTERN = "classpath*:case/bundles/*.json";

    private final Map<String, CaseBundle> bundles = new LinkedHashMap<>();
    private final CaseBundleLoader fallback;

    public CaseBundleRegistry(ObjectMapper objectMapper, CaseBundleLoader fallback) {
        this.fallback = fallback;
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver().getResources(PATTERN);
            for (Resource r : resources) {
                try (InputStream in = r.getInputStream()) {
                    CaseBundle b = objectMapper.readValue(in, CaseBundle.class);
                    if (b.caseId == null || b.standardQuestions.isEmpty()) {
                        log.warn("案例包不完整，跳过: {}", r.getFilename());
                        continue;
                    }
                    bundles.put(b.caseId, b);
                    log.info("案例包已注册 caseId={} questions={} fingerprint={}",
                            b.caseId, b.standardQuestions.size(), b.fingerprint());
                } catch (Exception e) {
                    log.warn("案例包加载失败，跳过: {}", r.getFilename(), e);
                }
            }
        } catch (Exception e) {
            log.warn("扫描案例包目录失败，仅使用内置案例", e);
        }
        if (bundles.isEmpty()) {
            bundles.put(fallback.get().caseId, fallback.get());
            log.info("未发现外部案例包，使用内置案例 caseId={}", fallback.get().caseId);
        }
    }

    public CaseBundle get(String caseId) {
        if (caseId == null || caseId.isBlank()) return null;
        return bundles.get(caseId.trim());
    }

    public List<CaseBundle> all() {
        return List.copyOf(bundles.values());
    }

    public List<Map<String, Object>> catalog() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (CaseBundle b : bundles.values()) {
            out.add(Map.of("caseId", b.caseId, "version", String.valueOf(b.version),
                    "questions", b.standardQuestions.size(), "fingerprint", b.fingerprint(),
                    "policyFields", b.policyData.size()));
        }
        return Collections.unmodifiableList(out);
    }

    /** 按可观测关键字段一致数自动选择最匹配案例；少于 2 项一致返回 null。 */
    public CaseBundle bestMatch(NormalizedTranscript transcript, CaseBindingGate gate) {
        CaseBundle best = null;
        int bestCount = 1;
        for (CaseBundle b : bundles.values()) {
            BindingResult r = gate.check(transcript, b);
            int count = r.matched().size();
            boolean conflict = r.mismatches().stream().anyMatch(m -> !isMaskOnly(m));
            if (!conflict && count > bestCount) {
                best = b;
                bestCount = count;
            }
        }
        return best;
    }

    private static boolean isMaskOnly(String mismatch) {
        return mismatch.contains("系统=***") || mismatch.contains("录音=***");
    }

    public int size() { return bundles.size(); }
}
