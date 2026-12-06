package com.aiworker.domain.api;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.aiworker.auth.model.UserEntity;
import com.aiworker.auth.service.AuthService;
import com.aiworker.common.result.R;
import com.aiworker.domain.config.BusinessDomainProperties;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.service.BusinessDomainService;
import com.aiworker.exception.aiworkerException;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/business-domains")
@RequiredArgsConstructor
public class BusinessDomainController {

    private final BusinessDomainService businessDomainService;
    private final AuthService authService;

    @PostMapping("/provision")
    public R<BusinessDomainEntity> provision(@RequestBody ProvisionRequest req, Authentication auth) {
        return R.ok(businessDomainService.provision(
                req.name, req.slug, req.description,
                req.codeDir, req.gitRepoUrl, req.baseBranch,
                req.concurrency, req.unitPricePerM, currentUserId(auth),
                req.agents));
    }

    private Long currentUserId(Authentication auth) {
        UserEntity user = auth == null ? null : authService.findByUsername(auth.getName());
        if (user == null) {
            throw new aiworkerException("err.auth.user_not_found",
                    "Authenticated user not found for domain provisioning");
        }
        return user.getId();
    }

    @GetMapping
    public R<List<BusinessDomainEntity>> list() {
        return R.ok(businessDomainService.listAll());
    }

    /**
     * {@code agents} 为空时使用 {@code aiworker.business-domain.agents} 默认清单；
     * 传入则只创建请求中的角色，供新域按需增删员工。
     */
    public record ProvisionRequest(
            String name, String slug, String description,
            String codeDir, String gitRepoUrl, String baseBranch,
            int concurrency, BigDecimal unitPricePerM,
            List<BusinessDomainProperties.AgentRole> agents) {}
}