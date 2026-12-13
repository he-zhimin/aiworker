package com.aiworker.codeproject.pr;

import com.aiworker.codeproject.model.CodeProjectEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * GitLab Merge Request 创建（REST v4）。
 */
@Component
public class GitLabPullRequestProvider implements PullRequestProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Override
    public String name() {
        return "gitlab";
    }

    @Override
    public PullRequestResult create(CodeProjectEntity project, PullRequestSpec spec, String token) {
        if (isBlank(project.getProviderApiBase())) {
            return PullRequestResult.failure(0,
                    "代码项目 " + project.getSlug() + " 未配置 provider_api_base（GitLab 根地址，例如 https://gitlab.example.com）");
        }
        if (isBlank(project.getProviderProjectRef())) {
            return PullRequestResult.failure(0,
                    "代码项目 " + project.getSlug() + " 未配置 provider_project_ref（GitLab 数字 project id 或 group/repo）");
        }
        URI uri = URI.create(stripTrailingSlash(project.getProviderApiBase())
                + "/api/v4/projects/" + encodeSegment(project.getProviderProjectRef()) + "/merge_requests");

        ObjectNode body = MAPPER.createObjectNode();
        body.put("source_branch", spec.sourceBranch());
        body.put("target_branch", spec.targetBranch());
        body.put("title", spec.title());
        if (!isBlank(spec.description())) {
            body.put("description", spec.description());
        }
        body.put("remove_source_branch", true);

        PrHttp.Response response = PrHttp.postJson(uri,
                Map.of("PRIVATE-TOKEN", token), body.toString());
        if (!response.ok()) {
            return PullRequestResult.failure(response.status(), response.errorText());
        }
        return PullRequestResult.ok(response.json().path("iid").asInt(-1),
                response.json().path("web_url").asText(""));
    }

    @Override
    public PullRequestStatus status(CodeProjectEntity project, int number, String token) {
        if (isBlank(project.getProviderApiBase())) {
            return PullRequestStatus.failed("代码项目 " + project.getSlug()
                    + " 未配置 provider_api_base（GitLab 根地址，例如 https://gitlab.example.com）");
        }
        if (isBlank(project.getProviderProjectRef())) {
            return PullRequestStatus.failed("代码项目 " + project.getSlug()
                    + " 未配置 provider_project_ref（GitLab 数字 project id 或 group/repo）");
        }
        URI uri = URI.create(stripTrailingSlash(project.getProviderApiBase())
                + "/api/v4/projects/" + encodeSegment(project.getProviderProjectRef())
                + "/merge_requests/" + number);

        PrHttp.Response response = PrHttp.getJson(uri, Map.of("PRIVATE-TOKEN", token));
        if (!response.ok()) {
            return PullRequestStatus.failed("HTTP " + response.status() + ": " + response.errorText());
        }
        if (response.json() == null) {
            return PullRequestStatus.failed("GitLab returned no JSON for merge request " + number);
        }
        boolean merged = !response.json().path("merged_at").isMissingNode()
                && !response.json().path("merged_at").isNull();
        return PullRequestStatus.ok(
                response.json().path("state").asText(""),
                merged,
                response.json().path("sha").asText(""),
                response.json().path("web_url").asText(""));
    }

    @Override
    public PullRequestResult merge(CodeProjectEntity project, int number, String token) {
        if (isBlank(project.getProviderApiBase()) || isBlank(project.getProviderProjectRef())) {
            return PullRequestResult.failure(0, "代码项目 " + project.getSlug() + " 未配置 GitLab provider 信息");
        }
        URI uri = URI.create(stripTrailingSlash(project.getProviderApiBase())
                + "/api/v4/projects/" + encodeSegment(project.getProviderProjectRef())
                + "/merge_requests/" + number + "/merge");
        PrHttp.Response response = PrHttp.putJson(uri, Map.of("PRIVATE-TOKEN", token), "{}");
        if (!response.ok()) {
            return PullRequestResult.failure(response.status(), response.errorText());
        }
        String url = response.json() == null ? "" : response.json().path("web_url").asText("");
        return PullRequestResult.ok(number, url);
    }

    /** GitLab 接受数字 id；group/repo 形式需 URL 编码整段路径。 */
    static String encodeSegment(String ref) {
        if (ref.chars().allMatch(Character::isDigit)) {
            return ref;
        }
        return URLEncoder.encode(ref, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String stripTrailingSlash(String s) {
        return s.endsWith("/") ? s.substring(0, s.length() - 1) : s;
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
