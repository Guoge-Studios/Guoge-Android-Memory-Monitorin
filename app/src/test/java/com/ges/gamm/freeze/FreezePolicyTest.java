package com.ges.gamm.freeze;

import com.ges.gamm.access.Commands;
import org.junit.Test;
import static org.junit.Assert.*;

public class FreezePolicyTest {
    @Test public void freezesOnlyEffectivelyEnabledApplicationsWithSupportedStates() {
        assertTrue(FreezePolicy.canFreeze(FreezePolicy.DEFAULT, true));
        assertTrue(FreezePolicy.canFreeze(FreezePolicy.ENABLED, true));
        assertFalse(FreezePolicy.canFreeze(FreezePolicy.DEFAULT, false));
        assertFalse(FreezePolicy.canFreeze(2, true));
        assertFalse(FreezePolicy.canFreeze(FreezePolicy.DISABLED, false));
        assertFalse(FreezePolicy.canFreeze(4, true));
    }

    @Test public void recordsRequestedStateOrDetectsConflictInBothDirections() {
        assertEquals(FreezePolicy.Outcome.APPLIED, FreezePolicy.evaluate(0, 3, 3));
        assertEquals(FreezePolicy.Outcome.APPLIED, FreezePolicy.evaluate(3, 1, 1));
        assertEquals(FreezePolicy.Outcome.UNCHANGED, FreezePolicy.evaluate(3, 0, 3));
        assertEquals(FreezePolicy.Outcome.CONFLICT, FreezePolicy.evaluate(3, 0, 1));
        assertEquals(FreezePolicy.Outcome.CONFLICT, FreezePolicy.evaluate(1, 3, 2));
    }

    @Test public void usesTheExactOriginalAppOverrideAndUser() {
        assertEquals("pm default-state --user 10 com.example.app", Commands.changePackage(10, "com.example.app", 0));
        assertEquals("pm enable --user 10 com.example.app", Commands.changePackage(10, "com.example.app", 1));
        assertEquals("pm disable-user --user 10 com.example.app", Commands.changePackage(10, "com.example.app", 3));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsShellSyntaxInTargetNames() {
        Commands.changePackage(0, "com.example.app; exit", 3);
    }
}
