package com.aiworker.codeproject.pr;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Map;

/**
 * GitHub Pull Request 创建（REST v3，api.github.com）。
 */
@Component
public class GitHubPullRequestProvider implements PullRequestProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String DEFAULT_API_BASE = "https://api.github.com";

    @Override
    public String name() {
        return "github";
    }

    @Override
    public PullRequestResult create(CodeProjectEntity project, PullRequestSpec spec, String token) {
        if (isBlank(project.getProviderProjectRef())) {
            return PullRequestResult.failure(0,
                    "代码项目 " + project.getSlug() + " 未配置 provider_project_ref（owner/repo）");
        }
        String base = isBlank(project.getProviderApiBase())
                ? DEFAULT_API_BASE : stripTrailingSlash(project.getProviderApiBase());
        URI uri = URI.create(base + "/repos/" + project.getProviderProjectRef() + "/pulls");

        ObjectNode body = MAPPER.createObjectNode();
        body.put("title", spec.title());
        body.put("head", spec.sourceBranch());
        body.put("base", spec.targetBranch());
        if (!isBlank(spec.description())) {
            body.put("body", spec.description());
        }

        PrHttp.Response response = PrHttp.postJson(uri, Map.of(
                "Authorization", "Bearer " + token,
                "Accept", "application/vnd.github+json",
                "X-GitHub-Api-Version", "2022-11-28"), body.toString());
        if (!response.ok()) {
            return PullRequestResult.failure(response.status(), response.errorText());
        }
        return PullRequestResult.ok(response.json().path("number").asInt(-1),
                response.json().path("html_url").asText(""));
    }

    @Override
    public PullRequestStatus status(CodeProjectEntity project, int number, String token) {
        if (isBlank(project.getProviderProjectRef())) {
            return PullRequestStatus.failed(
                    "代码项目 " + project.getSlug() + " 未配置 provider_project_ref（owner/repo）");
        }
        String base = isBlank(project.getProviderApiBase())
                ? DEFAULT_API_BASE : stripTrailingSlash(project.getProviderApiBase());
        URI uri = URI.create(base + "/repos/" + project.getProviderProjectRef() + "/pulls/" + number);

        PrHttp.Response response = PrHttp.getJson(uri, Map.of(
                "Authorization", "Bearer " + token,
                "Accept", "application/vnd.github+json",
                "X-GitHub-Api-Version", "2022-11-28"));
        if (!response.ok()) {
            return PullRequestStatus.failed("HTTP " + response.status() + ": " + response.errorText());
        }
        if (response.json() == null) {
            return PullRequestStatus.failed("GitHub returned no JSON for pull request " + number);
        }
        return PullRequestStatus.ok(
                response.json().path("state").asText(""),
                response.json().path("merged").asBoolean(false),
                response.json().path("merge_commit_sha").asText(""),
                response.json().path("html_url").asText(""));
    }

    private static String stripTrailingSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
