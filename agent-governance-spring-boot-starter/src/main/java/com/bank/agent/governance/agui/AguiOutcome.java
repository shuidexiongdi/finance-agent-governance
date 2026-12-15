package com.bank.agent.governance.agui;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * AG-UI 执行结果描述：业务适配器把 InvocationResult 转成协议可消费的形态。
 *
 * @param text       给用户展示的文本（会切分为 TEXT_MESSAGE_CONTENT 流）
 * @param approvalId HITL 审批单号；非空表示 run 以 interrupt 结束
 * @param approvalHint 审批提示（放入 interrupt 载荷）
 * @param state      业务状态快照（STATE_SNAPSHOT）
 */
public record AguiOutcome(String text, String approvalId, String approvalHint,
                          Map<String, Object> state) {

    public AguiOutcome {
        text = text == null ? "" : text;
        state = state == null ? new LinkedHashMap<>() : state;
    }

    public boolean interrupted() {
        return approvalId != null && !approvalId.isBlank();
    }
}
