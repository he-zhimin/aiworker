package com.aiworker.codeproject.pr;

import com.aiworker.codeproject.model.CodeProjectEntity;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 按项目档案的 {@code provider} 选择 PR 实现；{@code none} 或缺省时返回 null，
 * 由调用方给出可读错误（不静默回落任何默认平台）。
 */
@Component
public class PullRequestProviderFactory {

    private final Map<String, PullRequestProvider> providers = new HashMap<>();

    public PullRequestProviderFactory(List<PullRequestProvider> implementations) {
        for (PullRequestProvider provider : implementations) {
            providers.put(provider.name().toLowerCase(Locale.ROOT), provider);
        }
    }

    public PullRequestProvider resolve(CodeProjectEntity project) {
        if (project == null || project.getProvider() == null) {
            return null;
        }
        return providers.get(project.getProvider().trim().toLowerCase(Locale.ROOT));
    }

    public java.util.Set<String> supported() {
        return providers.keySet();
    }
}
