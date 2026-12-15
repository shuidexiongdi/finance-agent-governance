package com.bank.agent.governance.observability;

import com.bank.agent.governance.runtime.InvocationContext;

import java.util.Map;

/** Hook 事件数据提取扩展点（SPI）。 */
public interface HookLogFormatter {

    Map<String, Object> format(String stage, InvocationContext context, Throwable error);
}
