package com.aiworker.operations;

public record OperationCaller(long workspaceId, long userId, String username,
                              String globalRole, String channel, String remoteAddress) {

    public boolean authenticated() {
        return userId > 0 && username != null && !username.isBlank();
    }
}
