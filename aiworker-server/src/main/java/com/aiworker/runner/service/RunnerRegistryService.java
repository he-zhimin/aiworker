package com.aiworker.runner.service;

import com.aiworker.runner.RunnerProtocolVersion;
import com.aiworker.runner.model.WorkflowRunnerEntity;
import com.aiworker.runner.repository.WorkflowRunnerMapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;

/**
 * Runner registry: one-time plaintext tokens (stored as SHA-256), protocol
 * negotiation and disable/enable state. Disabling is immediate — the token
 * stops authenticating on the next request.
 */
@Service
public class RunnerRegistryService {

    public static final String STATUS_ACTIVE = "active";
    public static final String STATUS_DISABLED = "disabled";
    public static final String TOKEN_PREFIX = "rnr_";

    private final WorkflowRunnerMapper runners;
    private final Clock clock;
    private final long leaseSeconds;
    private final SecureRandom random = new SecureRandom();

    @Autowired
    public RunnerRegistryService(WorkflowRunnerMapper runners,
                                 @Value("${aiworker.workflow.remote.lease-seconds:60}") long leaseSeconds) {
        this(runners, Clock.systemUTC(), leaseSeconds);
    }

    RunnerRegistryService(WorkflowRunnerMapper runners, Clock clock, long leaseSeconds) {
        this.runners = runners;
        this.clock = clock;
        this.leaseSeconds = leaseSeconds;
    }

    public Registration register(long workspaceId, Long actorId, String name, String version,
                                 Integer protocolVersion, String capabilitiesJson) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("runner name is required: workspaceId=" + workspaceId);
        }
        int protocol = RunnerProtocolVersion.requireSupported(protocolVersion, "register");
        String token = newToken();
        Instant now = clock.instant();
        WorkflowRunnerEntity runner = new WorkflowRunnerEntity();
        runner.setWorkspaceId(workspaceId);
        runner.setName(name.trim());
        runner.setTokenHash(sha256(token));
        runner.setVersion(version);
        runner.setProtocolVersion(protocol);
        runner.setCapabilitiesJson(capabilitiesJson);
        runner.setStatus(STATUS_ACTIVE);
        runner.setCreatedBy(actorId);
        runner.setCreateTime(now);
        runner.setUpdateTime(now);
        runners.insert(runner);
        return new Registration(runner.getId(), token, protocol, leaseSeconds);
    }

    public Optional<WorkflowRunnerEntity> authenticate(String plaintextToken) {
        if (plaintextToken == null || plaintextToken.isBlank() || !plaintextToken.startsWith(TOKEN_PREFIX)) {
            return Optional.empty();
        }
        WorkflowRunnerEntity runner = runners.selectOne(new QueryWrapper<WorkflowRunnerEntity>()
                .eq("token_hash", sha256(plaintextToken))
                .eq("status", STATUS_ACTIVE)
                .last("LIMIT 1"));
        return Optional.ofNullable(runner);
    }

    public boolean heartbeat(long runnerId, String version, Integer protocolVersion) {
        int protocol = RunnerProtocolVersion.requireSupported(protocolVersion, "heartbeat:" + runnerId);
        Instant now = clock.instant();
        int updated = runners.update(null, new UpdateWrapper<WorkflowRunnerEntity>()
                .eq("id", runnerId)
                .eq("status", STATUS_ACTIVE)
                .set("version", version)
                .set("protocol_version", protocol)
                .set("last_heartbeat_at", now)
                .set("update_time", now));
        return updated > 0;
    }

    public void disable(long workspaceId, long runnerId) {
        Instant now = clock.instant();
        int updated = runners.update(null, new UpdateWrapper<WorkflowRunnerEntity>()
                .eq("id", runnerId)
                .eq("workspace_id", workspaceId)
                .set("status", STATUS_DISABLED)
                .set("update_time", now));
        if (updated == 0) {
            throw new IllegalArgumentException("runner not found: runnerId=" + runnerId
                    + ", workspaceId=" + workspaceId);
        }
    }

    public List<WorkflowRunnerEntity> list(long workspaceId) {
        return runners.selectList(new QueryWrapper<WorkflowRunnerEntity>()
                .eq("workspace_id", workspaceId)
                .orderByDesc("create_time"));
    }

    public long leaseSeconds() {
        return leaseSeconds;
    }

    private String newToken() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return TOKEN_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    public record Registration(long runnerId, String token, int protocolVersion, long leaseSeconds) {
    }
}
