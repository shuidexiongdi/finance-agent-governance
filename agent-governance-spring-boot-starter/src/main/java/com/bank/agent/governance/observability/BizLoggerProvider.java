package com.bank.agent.governance.observability;

/** BizLogger 输出扩展点（SPI）。生产可接日志平台/消息队列。 */
public interface BizLoggerProvider {

    void publish(BizEvent event);
}
