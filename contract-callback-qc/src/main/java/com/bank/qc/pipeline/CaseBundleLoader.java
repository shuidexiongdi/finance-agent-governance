package com.bank.qc.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.InputStream;

/** 加载单案例权威数据包（标准话术模板 + 系统数据 + 数据质量契约）。 */
@Component
public class CaseBundleLoader {

    private static final Logger log = LoggerFactory.getLogger(CaseBundleLoader.class);
    private static final String RESOURCE = "case/case-bundle.json";
    private final CaseBundle bundle;

    public CaseBundleLoader(ObjectMapper objectMapper) {
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(RESOURCE)) {
            if (in == null) throw new IllegalStateException("案例数据契约缺失: " + RESOURCE);
            this.bundle = objectMapper.readValue(in, CaseBundle.class);
        } catch (Exception e) {
            throw new IllegalStateException("加载案例数据契约失败: " + RESOURCE, e);
        }
        if (bundle.caseId == null || bundle.standardQuestions.isEmpty() || bundle.policyData.isEmpty()) {
            throw new IllegalStateException("案例数据契约不完整: " + RESOURCE);
        }
        log.info("案例数据契约已加载 caseId={} version={} questions={} policyFields={} conflicts={} gaps={} fingerprint={}",
                bundle.caseId, bundle.version, bundle.standardQuestions.size(), bundle.policyData.size(),
                bundle.qualityConflicts.size(), bundle.dataGaps.size(), bundle.fingerprint());
    }

    public CaseBundle get() { return bundle; }
}
