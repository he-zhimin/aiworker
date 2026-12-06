package com.aiworker.codeproject.pr;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Map;

/**
 * Gitea Pull Request 创建（REST v1）。Gitea 没有公共默认地址，
 * provider_api_base 必须显式配置（例如 https://gitea.example.com）。
 */
@Component
public class GiteaPullRequestProvider implements PullRequestProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String name() {
        return "gitea";
    }

    @Override
    public PullRequestResult create(CodeProjectEntity project, PullRequestSpec spec, String token) {
        if (isBlank(project.getProviderApiBase())) {
            return PullRequestResult.failure(0,
                    "代码项目 " + project.getSlug() + " 使用 gitea 时必须配置 provider_api_base（例如 https://gitea.example.com）");
        }
        if (isBlank(project.getProviderProjectRef())) {
            return PullRequestResult.failure(0,
                    "代码项目 " + project.getSlug() + " 未配置 provider_project_ref（owner/repo）");
        }
        URI uri = URI.create(stripTrailingSlash(project.getProviderApiBase())
                + "/api/v1/repos/" + project.getProviderProjectRef() + "/pulls");

        ObjectNode body = MAPPER.createObjectNode();
        body.put("title", spec.title());
        body.put("head", spec.sourceBranch());
        body.put("base", spec.targetBranch());
        if (!isBlank(spec.description())) {
            body.put("body", spec.description());
        }

        PrHttp.Response response = PrHttp.postJson(uri,
                Map.of("Authorization", "token " + token), body.toString());
        if (!response.ok()) {
            return PullRequestResult.failure(response.status(), response.errorText());
        }
        return PullRequestResult.ok(response.json().path("number").asInt(-1),
                response.json().path("html_url").asText(""));
    }

    @Override
    public PullRequestStatus status(CodeProjectEntity project, int number, String token) {
        if (isBlank(project.getProviderApiBase())) {
            return PullRequestStatus.failed("代码项目 " + project.getSlug()
                    + " 使用 gitea 时必须配置 provider_api_base（例如 https://gitea.example.com）");
        }
        if (isBlank(project.getProviderProjectRef())) {
            return PullRequestStatus.failed("代码项目 " + project.getSlug()
                    + " 未配置 provider_project_ref（owner/repo）");
        }
        URI uri = URI.create(stripTrailingSlash(project.getProviderApiBase())
                + "/api/v1/repos/" + project.getProviderProjectRef() + "/pulls/" + number);

        PrHttp.Response response = PrHttp.getJson(uri, Map.of("Authorization", "token " + token));
        if (!response.ok()) {
            return PullRequestStatus.failed("HTTP " + response.status() + ": " + response.errorText());
        }
        if (response.json() == null) {
            return PullRequestStatus.failed("Gitea returned no JSON for pull request " + number);
        }
        boolean merged = response.json().path("merged").asBoolean(false)
                || (!response.json().path("merged_at").isMissingNode()
                    && !response.json().path("merged_at").isNull());
        String mergeCommit = response.json().path("merged_commit_id").asText("");
        if (mergeCommit.isBlank()) {
            mergeCommit = response.json().path("merge_commit_sha").asText("");
        }
        return PullRequestStatus.ok(
                response.json().path("state").asText(""),
                merged,
                mergeCommit,
                response.json().path("html_url").asText(""));
    }

    private static String stripTrailingSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
