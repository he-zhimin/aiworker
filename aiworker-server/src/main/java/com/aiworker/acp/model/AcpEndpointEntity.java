package com.aiworker.acp.model;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * RFC-090 Phase 7 — ACP (Agent Communication Protocol) endpoint registry.
 *
 * <p>Each row describes one external coding agent that aiworker can
 * delegate to over stdio (codex / claude-code / opencode / qwen-code by
 * default). Bundled via Flyway V68 so the user only has to enable the
 * row once the matching CLI is on their PATH.
 */
@Data
@TableName("aiworker_acp_endpoint")
public class AcpEndpointEntity {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;

    /** Stable slug, lowercase. Referenced by skill manifests via {@code type: acp} + {@code endpoint:}. */
    private String name;

    private String displayName;
    private String description;

    /** Process command, e.g. {@code npx} or {@code codex}. */
    private String command;

    /**
     * JSON array of CLI args, e.g. {@code ["-y","@zed-industries/codex-acp"]}.
     * MyBatis Plus stores it as a string; the service layer parses on read.
     */
    @TableField(value = "args_json", updateStrategy = FieldStrategy.ALWAYS)
    private String argsJson;

    /** JSON object of environment variables to inject (merged onto System.getenv()). */
    @TableField(value = "env_json", updateStrategy = FieldStrategy.ALWAYS)
    private String envJson;

    /**
     * call_title | call_detail | update_detail (mirrors the ACP
     * {@code tool_parse_mode} convention). Drives how the wrapper
     * renders ACP tool-call events into aiworker's stream protocol.
     */
    private String toolParseMode;

    private Boolean builtin;
    /** When true, accept the agent's tool calls without re-prompting the user. */
    private Boolean trusted;
    private Boolean enabled;

    /** Stdio buffer ceiling in bytes; defaults to 50 MiB. */
    private Long stdioBufferLimitBytes;

    /** UNKNOWN / OK / ERROR — last test result. */
    private String lastStatus;

    private LocalDateTime lastTestedAt;
    @TableField(value = "last_error", updateStrategy = FieldStrategy.ALWAYS)
    private String lastError;

    private Long workspaceId;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    private Integer deleted;

    // Explicit getters/setters to workaround Lombok compilation issue
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDisplayName() { return displayName; }
    public void setDisplayName(String displayName) { this.displayName = displayName; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getCommand() { return command; }
    public void setCommand(String command) { this.command = command; }
    public String getArgsJson() { return argsJson; }
    public void setArgsJson(String argsJson) { this.argsJson = argsJson; }
    public String getEnvJson() { return envJson; }
    public void setEnvJson(String envJson) { this.envJson = envJson; }
    public String getToolParseMode() { return toolParseMode; }
    public void setToolParseMode(String toolParseMode) { this.toolParseMode = toolParseMode; }
    public Boolean getBuiltin() { return builtin; }
    public void setBuiltin(Boolean builtin) { this.builtin = builtin; }
    public Boolean getTrusted() { return trusted; }
    public void setTrusted(Boolean trusted) { this.trusted = trusted; }
    public Boolean getEnabled() { return enabled; }
    public void setEnabled(Boolean enabled) { this.enabled = enabled; }
    public Long getStdioBufferLimitBytes() { return stdioBufferLimitBytes; }
    public void setStdioBufferLimitBytes(Long stdioBufferLimitBytes) { this.stdioBufferLimitBytes = stdioBufferLimitBytes; }
    public String getLastStatus() { return lastStatus; }
    public void setLastStatus(String lastStatus) { this.lastStatus = lastStatus; }
    public LocalDateTime getLastTestedAt() { return lastTestedAt; }
    public void setLastTestedAt(LocalDateTime lastTestedAt) { this.lastTestedAt = lastTestedAt; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Long getWorkspaceId() { return workspaceId; }
    public void setWorkspaceId(Long workspaceId) { this.workspaceId = workspaceId; }
    public LocalDateTime getCreateTime() { return createTime; }
    public void setCreateTime(LocalDateTime createTime) { this.createTime = createTime; }
    public LocalDateTime getUpdateTime() { return updateTime; }
    public void setUpdateTime(LocalDateTime updateTime) { this.updateTime = updateTime; }
    public Integer getDeleted() { return deleted; }
    public void setDeleted(Integer deleted) { this.deleted = deleted; }
}
