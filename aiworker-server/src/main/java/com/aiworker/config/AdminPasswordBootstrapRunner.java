package com.aiworker.config;

import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.repository.UserMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * 出厂管理员口令保护。
 *
 * <p>种子脚本（{@code db/data-*.sql}）会插入一个固定默认口令的 {@code admin}
 * 账号，方便首次试用；生产部署必须在对外提供服务前替换。本 runner 每次启动
 * 检查该账号：
 * <ul>
 *   <li>仍使用种子口令且设置了 {@code aiworker.security.admin-initial-password}
 *       （环境变量 {@code AIWORKER_ADMIN_INITIAL_PASSWORD}）→ 覆盖为该值；</li>
 *   <li>仍使用种子口令但未设置该变量 → 记录 WARN，提示尽快修改；</li>
 *   <li>口令已被修改 → 不做任何事（绝不覆盖用户自设口令）。</li>
 * </ul>
 * 失败只记日志，不影响启动：数据库可能尚未播种（桌面模式等待语言选择）。
 */
@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class AdminPasswordBootstrapRunner implements ApplicationRunner {

    /** 与 db/data-*.sql 中 admin 行完全一致的种子哈希（口令 admin123）。 */
    private static final String SEED_ADMIN_HASH =
            "$2a$10$7JB720yubVSZvUI0rEqK/.VqGOZTH.ulu33dHOiBE8ByOhJIrdAu2";

    private final UserMapper userMapper;
    private final BCryptPasswordEncoder passwordEncoder;

    @Value("${aiworker.security.admin-initial-password:}")
    private String initialPassword;

    @Override
    public void run(ApplicationArguments args) {
        applyInitialPasswordOverride();
    }

    /**
     * 若 admin 仍是种子口令：有配置则替换，无配置则告警。
     * 由 {@link DatabaseBootstrapRunner#initWithLocale} 在播种后再次调用，
     * 以覆盖桌面模式“先启动、后选语言播种”的时序。
     */
    public void applyInitialPasswordOverride() {
        try {
            UserEntity admin = userMapper.selectOne(new LambdaQueryWrapper<UserEntity>()
                    .eq(UserEntity::getUsername, "admin"));
            if (admin == null || !SEED_ADMIN_HASH.equals(admin.getPassword())) {
                return;
            }
            if (initialPassword != null && !initialPassword.isBlank()) {
                admin.setPassword(passwordEncoder.encode(initialPassword.trim()));
                userMapper.updateById(admin);
                log.info("Admin password replaced from AIWORKER_ADMIN_INITIAL_PASSWORD");
            } else {
                log.warn("Admin account still uses the documented default password. "
                        + "Set AIWORKER_ADMIN_INITIAL_PASSWORD (or change it in the UI) "
                        + "before exposing this deployment.");
            }
        } catch (Exception e) {
            log.debug("Admin password bootstrap skipped: {}", e.getMessage());
        }
    }
}