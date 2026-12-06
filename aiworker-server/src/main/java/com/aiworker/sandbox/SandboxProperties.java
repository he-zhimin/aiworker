package com.aiworker.sandbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "aiworker.sandbox")
public class SandboxProperties {

    public enum TrustMode { Local, SandboxOnly }

    private boolean enabled;
    private String image = "aiworker-sandbox:21";
    private long memoryBytes = 1_073_741_824L;
    private long diskQuotaBytes = 1_073_741_824L;
    private long cpuQuota = 100_000L;
    private int pidsLimit = 256;
    private String user = "auto";
    private int maxOutputBytes = 10_000;
    private TrustMode trustMode = TrustMode.Local;

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getImage() { return image; }
    public void setImage(String image) { this.image = image; }
    public long getMemoryBytes() { return memoryBytes; }
    public void setMemoryBytes(long memoryBytes) { this.memoryBytes = memoryBytes; }
    public long getDiskQuotaBytes() { return diskQuotaBytes; }
    public void setDiskQuotaBytes(long diskQuotaBytes) { this.diskQuotaBytes = diskQuotaBytes; }
    public long getCpuQuota() { return cpuQuota; }
    public void setCpuQuota(long cpuQuota) { this.cpuQuota = cpuQuota; }
    public int getPidsLimit() { return pidsLimit; }
    public void setPidsLimit(int pidsLimit) { this.pidsLimit = pidsLimit; }
    public String getUser() { return user; }
    public void setUser(String user) { this.user = user; }
    public int getMaxOutputBytes() { return maxOutputBytes; }
    public void setMaxOutputBytes(int maxOutputBytes) { this.maxOutputBytes = maxOutputBytes; }
    public TrustMode getTrustMode() { return trustMode; }
    public void setTrustMode(TrustMode trustMode) {
        this.trustMode = trustMode == null ? TrustMode.Local : trustMode;
    }

    /**
     * Host processes are only reachable when the sandbox is off and the
     * operator has not demanded sandbox-only execution.
     */
    public boolean hostExecutionAllowed() {
        return !enabled && trustMode == TrustMode.Local;
    }

    /** True when the operator forbids any host-side execution path. */
    public boolean sandboxRequired() {
        return trustMode == TrustMode.SandboxOnly;
    }
}
