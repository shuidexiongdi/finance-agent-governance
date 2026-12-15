package com.bank.agent.governance.hitl;

import com.bank.agent.governance.common.GovernanceException;

/** 抛出后由接入层返回审批卡片；审批通过后用同一 threadId 恢复执行。 */
public class ApprovalRequiredException extends GovernanceException {
    private final String approvalId;
    private final String tool;

    public ApprovalRequiredException(String approvalId, String tool) {
        super("敏感操作需要人工审批: tool=" + tool + ", approvalId=" + approvalId);
        this.approvalId = approvalId;
        this.tool = tool;
    }

    public String getApprovalId() { return approvalId; }
    public String getTool() { return tool; }
}
