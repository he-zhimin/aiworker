package com.aiworker.auth.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import com.aiworker.agent.service.AvatarStorageService;
import com.aiworker.auth.model.LoginRequest;
import com.aiworker.auth.model.LoginResponse;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AgentAccessService;
import com.aiworker.auth.service.AuthService;
import com.aiworker.common.result.R;
import com.aiworker.exception.aiworkerException;
import com.aiworker.workspace.core.annotation.RequireGlobalAdmin;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 认证接口
 *
 * @author aiworker Team
 */
@Tag(name = "认证管理")
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final AgentAccessService agentAccessService;
    private final AvatarStorageService avatarStorageService;

    @Operation(summary = "获取当前登录用户信息")
    @GetMapping("/me")
    public R<UserEntity> me(Authentication auth) {
        return R.ok(currentUser(auth));
    }

    @Operation(summary = "上传当前账号头像")
    @PostMapping(value = "/avatar", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public R<Map<String, String>> uploadAvatar(@RequestPart("file") MultipartFile file,
                                                Authentication auth) throws IOException {
        UserEntity me = currentUser(auth);
        String url = avatarStorageService.storeUserAvatar(file);
        authService.updateAvatar(me.getId(), url);
        return R.ok(Map.of("url", url));
    }

    @Operation(summary = "恢复默认账号头像")
    @DeleteMapping("/avatar")
    public R<Void> clearAvatar(Authentication auth) {
        UserEntity me = currentUser(auth);
        authService.updateAvatar(me.getId(), null);
        return R.ok();
    }

    @Operation(summary = "用户登录")
    @PostMapping("/login")
    public R<LoginResponse> login(@RequestBody LoginRequest request) {
        return R.ok(authService.login(request));
    }

    @Operation(summary = "获取用户列表")
    @GetMapping("/users")
    @RequireGlobalAdmin
    public R<List<UserEntity>> listUsers() {
        return R.ok(authService.listUsers());
    }

    @Operation(summary = "创建用户")
    @PostMapping("/users")
    @RequireGlobalAdmin
    public R<UserEntity> createUser(@RequestBody UserEntity user) {
        return R.ok(authService.createUser(user));
    }

    @Operation(summary = "删除账号")
    @DeleteMapping("/users/{id}")
    @RequireGlobalAdmin
    public R<Void> deleteUser(@PathVariable Long id, Authentication auth) {
        UserEntity me = currentUser(auth);
        if (me.getId().equals(id)) {
            return R.fail(400, "不能删除当前登录账号");
        }
        UserEntity target = authService.findById(id);
        if (target == null) {
            return R.fail(404, "用户不存在");
        }
        if ("admin".equalsIgnoreCase(target.getRole()) && authService.countEnabledAdmins() <= 1) {
            return R.fail(400, "至少保留一个管理员");
        }
        agentAccessService.clearAccess(id);
        authService.deleteUser(id);
        return R.ok();
    }

    @Operation(summary = "获取账号的员工可见范围")
    @GetMapping("/users/{id}/agent-access")
    @RequireGlobalAdmin
    public R<Map<String, Object>> getAgentAccess(@PathVariable Long id) {
        UserEntity user = authService.findById(id);
        if (user == null) {
            throw new aiworkerException("err.auth.user_not_found", "用户不存在");
        }
        return R.ok(Map.of(
                "scope", user.getAgentScope() == null ? AgentAccessService.SCOPE_ALL : user.getAgentScope(),
                "agentIds", agentAccessService.assignedAgentIds(id)));
    }

    @Operation(summary = "设置账号的员工可见范围")
    @PutMapping("/users/{id}/agent-access")
    @RequireGlobalAdmin
    public R<Void> setAgentAccess(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        String scope = body.get("scope") == null ? AgentAccessService.SCOPE_ALL : String.valueOf(body.get("scope"));
        List<Long> agentIds = new ArrayList<>();
        Object raw = body.get("agentIds");
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Number number) {
                    agentIds.add(number.longValue());
                } else if (item != null && !String.valueOf(item).isBlank()) {
                    agentIds.add(Long.valueOf(String.valueOf(item)));
                }
            }
        }
        agentAccessService.replaceAccess(id, scope, agentIds);
        return R.ok();
    }

    @Operation(summary = "管理员重置账号密码")
    @PutMapping("/users/{id}/reset-password")
    @RequireGlobalAdmin
    public R<Void> resetPassword(@PathVariable Long id, @RequestBody Map<String, String> body) {
        String newPassword = body != null ? body.get("newPassword") : null;
        if (newPassword == null || newPassword.isBlank()) {
            return R.fail(400, "新密码不能为空");
        }
        authService.resetPassword(id, newPassword);
        return R.ok();
    }

    @Operation(summary = "修改密码")
    @PutMapping("/users/{id}/password")
    public R<Void> changePassword(
            @PathVariable Long id,
            @RequestParam String oldPassword,
            @RequestParam String newPassword,
            Authentication auth) {
        // Resolve user from the JWT principal — the {id} path segment is
        // informational. A user may only change their own password.
        UserEntity me = authService.findByUsername(auth.getName());
        if (me == null) {
            throw new aiworkerException("err.auth.user_not_found", "用户不存在");
        }
        authService.changePassword(me.getId(), oldPassword, newPassword);
        return R.ok();
    }

    private UserEntity currentUser(Authentication auth) {
        if (auth == null) {
            throw new aiworkerException("err.auth.unauthenticated", 401, "未登录");
        }
        UserEntity me = authService.findByUsername(auth.getName());
        if (me == null) {
            throw new aiworkerException("err.auth.user_not_found", "用户不存在");
        }
        return me;
    }
}
