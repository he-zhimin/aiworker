package com.aiworker.config;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import com.aiworker.auth.interceptor.AgentAccessInterceptor;
import com.aiworker.kbopen.auth.KbScopeInterceptor;
import com.aiworker.sop.SopProperties;

/**
 * Web MVC 配置（跨域、拦截器等）
 *
 * @author aiworker Team
 */
@Configuration
@RequiredArgsConstructor
@EnableConfigurationProperties({GraphObservationProperties.class, ConversationWindowProperties.class, ToolTimeoutProperties.class,
        ReasoningRetentionProperties.class, SopProperties.class})
public class WebMvcConfig implements WebMvcConfigurer {

    private final WorkspaceAccessInterceptor workspaceAccessInterceptor;
    private final KbScopeInterceptor kbScopeInterceptor;
    private final AgentAccessInterceptor agentAccessInterceptor;

    /** CORS allowed origins, comma-separated. Default "*" for dev, restrict in production. */
    @Value("${aiworker.cors.allowed-origins:*}")
    private String allowedOrigins;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(workspaceAccessInterceptor)
                .addPathPatterns("/api/**");
        // KB Open API scope+ownership checks (A1). Runs after KbOpenApiAuthFilter
        // injected the KbApiKeyContext into the request attributes.
        registry.addInterceptor(kbScopeInterceptor)
                .addPathPatterns("/api/v1/open/kb/**");
        // 员工级接口：/api/v1/agents/{agentId}/** 校验账号可见范围。
        registry.addInterceptor(agentAccessInterceptor)
                .addPathPatterns("/api/v1/agents/**");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns(allowedOrigins.split(","))
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }

    /**
     * Expose per-skill bundled assets (logos, screenshots, ...) at
     * {@code /skill-assets/<skillName>/...}.
     *
     * <p>Source layout: {@code src/main/resources/skills/<name>/assets/<file>}.
     * Built-in skills can ship icons / hero images alongside SKILL.md without
     * polluting {@code src/main/resources/static/} (gitignored — that path is
     * the aiworker-ui Vite build output).
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/skill-assets/**")
                .addResourceLocations("classpath:/skills/")
                .setCachePeriod(86400);
        // 用户上传的员工头像。文件名是随机 UUID，URL 保存到 aiworker_agent.icon。
        registry.addResourceHandler("/agent-avatars/**")
                .addResourceLocations(StorageLocations.resourceLocation("agent-avatars"))
                .setCachePeriod(86400);
        // 当前登录账号的自定义头像，URL 保存到 aiworker_user.avatar。
        registry.addResourceHandler("/user-avatars/**")
                .addResourceLocations(StorageLocations.resourceLocation("user-avatars"))
                .setCachePeriod(86400);
    }
}
