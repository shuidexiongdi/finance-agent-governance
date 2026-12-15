package com.bank.agent.governance.runtime;

/** 统一执行管线 Hook。order 越小越先 before，after/onError 逆序执行。 */
public interface InvocationHook {

    String name();

    default int order() {
        return 500;
    }

    default void before(InvocationContext context) {
    }

    default void after(InvocationContext context) {
    }

    default void onError(InvocationContext context, Throwable error) {
    }

    /** 被前置 Hook 阻断后，后续 Hook 是否仍执行 after/onError。 */
    default boolean skipWhenBlocked() {
        return true;
    }
}
