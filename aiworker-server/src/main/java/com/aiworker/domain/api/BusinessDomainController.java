package com.aiworker.domain.api;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.aiworker.common.result.R;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.service.BusinessDomainService;

import java.math.BigDecimal;
import java.util.List;

@RestController
@RequestMapping("/api/v1/business-domains")
@RequiredArgsConstructor
public class BusinessDomainController {

    private final BusinessDomainService businessDomainService;

    @PostMapping("/provision")
    public R<BusinessDomainEntity> provision(@RequestBody ProvisionRequest req) {
        return R.ok(businessDomainService.provision(
                req.name, req.slug, req.description,
                req.codeDir, req.gitRepoUrl, req.baseBranch,
                req.concurrency, req.unitPricePerM, 1L /* creator */));
    }

    @GetMapping
    public R<List<BusinessDomainEntity>> list() {
        return R.ok(businessDomainService.listAll());
    }

    public record ProvisionRequest(
            String name, String slug, String description,
            String codeDir, String gitRepoUrl, String baseBranch,
            int concurrency, BigDecimal unitPricePerM) {}
}