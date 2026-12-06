package com.aiworker.operations.mcp;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "aiworker.operations.mcp")
public class McpOperationProperties {

    private boolean enabled = false;
    private String path = "/api/v1/mcp";
    private String serverName = "aiworker";
    private String serverVersion = "1.0.0";
    private String stdioTokenFile = "";

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path == null || path.isBlank() ? "/api/v1/mcp" : path;
    }

    public String getServerName() {
        return serverName;
    }

    public void setServerName(String serverName) {
        this.serverName = serverName;
    }

    public String getServerVersion() {
        return serverVersion;
    }

    public void setServerVersion(String serverVersion) {
        this.serverVersion = serverVersion;
    }

    public String getStdioTokenFile() {
        return stdioTokenFile;
    }

    public void setStdioTokenFile(String stdioTokenFile) {
        this.stdioTokenFile = stdioTokenFile == null ? "" : stdioTokenFile.trim();
    }
}
