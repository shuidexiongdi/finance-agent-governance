package com.bank.qc.service;

import com.bank.agent.governance.common.RiskLevel;
import com.bank.agent.governance.hitl.Sensitive;
import com.bank.qc.model.QcResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 独立的质检报告提交 Bean。
 * 必须独立成 Bean：@Sensitive 基于 Spring AOP 代理，若与调用方在同一个类里
 * 通过 this.submitReport() 自调用，代理不会生效，HITL 会被绕过。
 */
@Component
public class QcReportSubmitter {

    private static final Logger log = LoggerFactory.getLogger(QcReportSubmitter.class);

    /** 高风险质检结论提交：治理层 @Sensitive 切面强制挂起等待合规审批。 */
    @Sensitive(value = "qc.submit_report", level = RiskLevel.HIGH,
               approverRole = "COMPLIANCE", reason = "契约回访质检不通过结论提交")
    public void submit(QcResult result) {
        log.info("质检报告已提交 verdict={} issues={}", result.getVerdict(), result.getIssues().size());
    }
}
