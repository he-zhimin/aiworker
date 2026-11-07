package com.aiworker.auth.model;

import lombok.Data;

/**
 * 登录请求
 *
 * @author aiworker Team
 */
@Data
public class LoginRequest {
    private String username;
    private String password;
}
