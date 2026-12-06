package com.ges.gamm.freeze;

final class FreezePolicy {
    static final int DEFAULT = 0;
    static final int ENABLED = 1;
    static final int DISABLED = 3;

    enum Outcome { APPLIED, UNCHANGED, CONFLICT }

    private FreezePolicy() {}

    static boolean canFreeze(int state, boolean effectivelyEnabled) {
        return effectivelyEnabled && (state == DEFAULT || state == ENABLED);
    }

    static Outcome evaluate(int original, int requested, int observed) {
        if (observed == requested) return Outcome.APPLIED;
        if (observed == original) return Outcome.UNCHANGED;
        return Outcome.CONFLICT;
    }
}
