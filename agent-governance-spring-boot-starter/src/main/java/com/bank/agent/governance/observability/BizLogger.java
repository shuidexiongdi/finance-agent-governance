package com.bank.agent.governance.observability;

import java.util.ArrayList;
import java.util.List;

/** 业务埋点统一门面。所有输出经 BizLoggerProvider 分发。 */
public class BizLogger {

    private final List<BizLoggerProvider> providers;

    public BizLogger(List<BizLoggerProvider> providers) {
        this.providers = new ArrayList<>(providers);
    }

    public void log(BizEvent event) {
        for (BizLoggerProvider provider : providers) {
            try {
                provider.publish(event);
            } catch (Exception e) {
                // 观测失败不能影响主链路
                org.slf4j.LoggerFactory.getLogger(BizLogger.class)
                        .warn("BizLoggerProvider 输出失败 provider={}", provider.getClass().getSimpleName(), e);
            }
        }
    }
}
