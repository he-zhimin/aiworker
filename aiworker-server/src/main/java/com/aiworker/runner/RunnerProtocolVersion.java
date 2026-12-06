package com.aiworker.runner;

import java.util.Set;

/**
 * Runner wire protocol versions the server can serve. Runners negotiate on
 * registration and announce their version on every heartbeat; an unsupported
 * version is rejected so an operator can roll the runner back to a supported
 * release instead of silently misbehaving.
 */
public final class RunnerProtocolVersion {

    public static final int CURRENT = 1;
    public static final Set<Integer> SUPPORTED = Set.of(CURRENT);

    private RunnerProtocolVersion() {
    }

    public static int requireSupported(Integer protocolVersion, String context) {
        int value = protocolVersion == null ? 0 : protocolVersion;
        if (!SUPPORTED.contains(value)) {
            throw new RunnerProtocolMismatchException("unsupported runner protocol: context=" + context
                    + ", runnerProtocolVersion=" + value + ", supported=" + SUPPORTED);
        }
        return value;
    }
}
