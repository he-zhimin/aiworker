package com.aiworker.domain.config;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import com.aiworker.domain.model.BusinessDomainEntity;
import com.aiworker.domain.service.BusinessDomainService;

import java.math.BigDecimal;

@Component
@RequiredArgsConstructor
@Order(10)
public class BusinessDomainSeeder implements ApplicationRunner {

    private final BusinessDomainService businessDomainService;

    @Override
    public void run(ApplicationArguments args) {
        seed("SRM", "srm", "供应商管理域", 1, new BigDecimal("10.00"));
        seed("TMS", "tms", "运输管理域", 1, new BigDecimal("10.00"));
        seed("WMS", "wms", "仓库管理域", 1, new BigDecimal("10.00"));
    }

    private void seed(String name, String slug, String desc, int concurrency, BigDecimal unitPrice) {
        try {
            if (businessDomainService.findBySlug(slug) != null) {
                return; // 已存在,幂等跳过
            }
            // codeDir / gitRepoUrl 留空占位,SRM 验证时由用户通过接口补全或手动更新
            businessDomainService.provision(
                    name, slug, desc, "", "", "main", concurrency, unitPrice, 1L);
        } catch (Exception e) {
            // 启动期不因单个域失败阻断应用;记录日志后继续
        }
    }
}