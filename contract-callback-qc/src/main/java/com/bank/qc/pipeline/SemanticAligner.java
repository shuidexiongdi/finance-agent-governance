package com.bank.qc.pipeline;

import java.util.List;

/**
 * L4c 语义对齐层：只在证据边界内做语义判定。
 *
 * <p>允许：应答五类分类（含口语变体）、组合应答、含糊→解释→再确认链、
 * 话术「语义表达正确即可」、题目归属。禁止：猜问卷勾选、换证编码、回执日期等系统事实。
 * 输出强制引用原始证据行号，作为有独立门禁的判定层，而非降级为 LOW 的提示。</p>
 */
public interface SemanticAligner {

    List<VerdictEvidence> align(NormalizedTranscript transcript, List<QuestionUnit> units);

    /** 判定层标识，用于诊断与门禁（OFFLINE_LEXICON / LLM_DEEPSEEK）。 */
    String name();

    boolean llmBacked();
}
