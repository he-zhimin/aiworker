package com.aiworker.sandbox;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SandboxTrustModeTest {

    @Test
    void defaultsToLocalAndAllowsHostWhenSandboxDisabled() {
        SandboxProperties props = new SandboxProperties();

        assertEquals(SandboxProperties.TrustMode.Local, props.getTrustMode());
        assertTrue(props.hostExecutionAllowed());
        assertFalse(props.sandboxRequired());
    }

    @Test
    void sandboxOnlyForbidsHostExecution() {
        SandboxProperties props = new SandboxProperties();
        props.setTrustMode(SandboxProperties.TrustMode.SandboxOnly);

        assertFalse(props.hostExecutionAllowed());
        assertTrue(props.sandboxRequired());

        props.setEnabled(true);
        assertFalse(props.hostExecutionAllowed());
        assertTrue(props.sandboxRequired());
    }

    @Test
    void enabledSandboxForbidsHostFallbackEvenInLocalMode() {
        SandboxProperties props = new SandboxProperties();
        props.setEnabled(true);

        assertEquals(SandboxProperties.TrustMode.Local, props.getTrustMode());
        assertFalse(props.hostExecutionAllowed());
        assertFalse(props.sandboxRequired());
    }

    @Test
    void nullTrustModeFallsBackToLocal() {
        SandboxProperties props = new SandboxProperties();
        props.setTrustMode(null);

        assertEquals(SandboxProperties.TrustMode.Local, props.getTrustMode());
        assertTrue(props.hostExecutionAllowed());
    }
}
