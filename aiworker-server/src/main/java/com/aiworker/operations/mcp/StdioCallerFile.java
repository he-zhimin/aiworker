package com.aiworker.operations.mcp;

import cn.hutool.json.JSONObject;
import cn.hutool.json.JSONUtil;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.exception.aiworkerException;
import com.aiworker.operations.OperationCaller;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;

public final class StdioCallerFile {

    private StdioCallerFile() {
    }

    public static OperationCaller load(Path path, McpCallerResolver resolver) {
        if (path == null || !Files.isRegularFile(path)) {
            throw new aiworkerException(500, "stdio token file not found: path=" + path);
        }
        rejectGroupOrOtherReadable(path);
        String content;
        try {
            content = Files.readString(path);
        } catch (IOException e) {
            throw new aiworkerException(500, "stdio token file unreadable: path=" + path
                    + ", error=" + e.getMessage());
        }
        JSONObject json;
        try {
            json = JSONUtil.parseObj(content);
        } catch (RuntimeException e) {
            throw new aiworkerException(500, "stdio token file must be JSON: path=" + path);
        }
        String token = json.getStr("token");
        if (token == null || token.isBlank()) {
            throw new aiworkerException(500, "stdio token file is missing a non-empty token: path=" + path);
        }
        UserEntity user = resolver.verifyToken(token.trim());
        long workspaceId = json.getLong("workspaceId", 0L);
        return new OperationCaller(workspaceId, user.getId(), user.getUsername(),
                user.getRole(), "mcp-stdio", null);
    }

    private static void rejectGroupOrOtherReadable(Path path) {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            if (permissions.contains(PosixFilePermission.GROUP_READ)
                    || permissions.contains(PosixFilePermission.OTHERS_READ)) {
                throw new aiworkerException(500, "stdio token file must not be group/other readable: path=" + path);
            }
        } catch (UnsupportedOperationException ignored) {
            // Windows / non-POSIX filesystems.
        } catch (IOException e) {
            throw new aiworkerException(500, "stdio token file permissions unreadable: path=" + path);
        }
    }
}
