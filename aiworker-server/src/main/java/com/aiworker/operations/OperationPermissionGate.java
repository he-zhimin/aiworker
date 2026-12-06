package com.aiworker.operations;

import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.service.WorkspaceService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 与 WorkspaceAccessInterceptor 保持一致的授权语义：RBAC 关闭时
 * admin/owner 只允许全局管理员，viewer/member 允许任意登录账号；
 * RBAC 开启时全局管理员直通，其余按工作区成员角色比较。
 */
@Component
public class OperationPermissionGate {

    private final WorkspaceService workspaces;
    private final boolean rbacEnabled;

    @org.springframework.beans.factory.annotation.Autowired
    public OperationPermissionGate(WorkspaceService workspaces,
                                   @Value("${aiworker.workspace.rbac.enabled:false}") boolean rbacEnabled) {
        this.workspaces = workspaces;
        this.rbacEnabled = rbacEnabled;
    }

    public void check(OperationCaller caller, OperationDefinition definition) {
        if (caller == null || !caller.authenticated()) {
            throw new aiworkerException(401, "operation unauthorized: operationId="
                    + definition.id() + ", reason=authentication required");
        }
        String minRole = definition.minRole();
        boolean globalAdmin = "admin".equalsIgnoreCase(caller.globalRole());

        if (!rbacEnabled) {
            if (("admin".equals(minRole) || "owner".equals(minRole)) && !globalAdmin) {
                throw new aiworkerException(403, "operation denied: operationId=" + definition.id()
                        + ", minRole=" + minRole + ", username=" + caller.username()
                        + ", reason=global administrator role required");
            }
            return;
        }
        if (globalAdmin) {
            return;
        }
        if (workspaces == null || !workspaces.hasPermissionCached(
                caller.workspaceId(), caller.userId(), minRole)) {
            throw new aiworkerException(403, "operation denied: operationId=" + definition.id()
                    + ", minRole=" + minRole + ", workspaceId=" + caller.workspaceId()
                    + ", username=" + caller.username());
        }
    }
}
