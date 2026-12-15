package com.bank.agent.governance.runtime.hook;

import com.bank.agent.governance.eval.EvalHook;
import com.bank.agent.governance.eval.EvalSample;
import com.bank.agent.governance.runtime.InvocationContext;
import com.bank.agent.governance.runtime.InvocationHook;
import com.bank.agent.governance.runtime.InvocationStage;

/** 评测采集 Hook：应用在执行器里放入 evalSample，本 Hook 统一落库。 */
public class EvalCaptureHook implements InvocationHook {

    private final EvalHook evalHook;

    public EvalCaptureHook(EvalHook evalHook) {
        this.evalHook = evalHook;
    }

    @Override
    public String name() {
        return "eval-capture";
    }

    @Override
    public int order() {
        return InvocationStage.EVAL.order();
    }

    /** 由调用方置位：评测跑批时样本由 EvalRunner 统一落库，管线不再重复埋点。 */
    public static final String SKIP_CAPTURE_ATTRIBUTE = "eval.skipPipelineCapture";

    @Override
    public void after(InvocationContext context) {
        if (Boolean.TRUE.equals(context.getAttribute(SKIP_CAPTURE_ATTRIBUTE, Boolean.class))) {
            return;
        }
        EvalSample sample = context.getAttribute("evalSample", EvalSample.class);
        if (sample != null) {
            evalHook.record(sample);
        }
    }
}
