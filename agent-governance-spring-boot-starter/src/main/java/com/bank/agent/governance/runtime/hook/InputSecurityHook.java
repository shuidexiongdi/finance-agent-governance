package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.config.GovernanceProperties;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;
import com.bank.agent.governance.security.InputSecurityFilter;
import com.bank.agent.governance.security.SecurityPolicy;

/** 输入安全 Hook：在意图路由之前拦截注入/违规内容。 */
public class InputSecurityHook implements InvocationHook {

    private final InputSecurityFilter filter;
    private final GovernanceProperties.Security props;

    public InputSecurityHook(InputSecurityFilter filter, GovernanceProperties props) {
        this.filter = filter;
        this.props = props.getSecurity();
    }

    @Override
    public String name() {
        return "input-security";
    }

    @Override
    public int order() {
        return InvocationStage.INPUT_SECURITY.order();
    }

    @Override
    public void before(InvocationContext context) {
        if (!props.isEnabled()) {
            return;
        }
        String input = context.getAttribute("security.input", String.class);
        if (input == null) {
            input = context.getQuery();
        }
        SecurityPolicy.Decision decision = filter.enforce(input, context.getTenantId(), context.getScenario());
        context.setAttribute("security.decision", decision);
        context.stage("INPUT_SECURITY");
    }
}
