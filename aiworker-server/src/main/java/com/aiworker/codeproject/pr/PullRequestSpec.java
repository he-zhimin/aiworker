package com.aiworker.codeproject.pr;

/**
 * 新建 PR/MR 的入参——与具体托管平台无关。
 */
public record PullRequestSpec(String sourceBranch, String targetBranch, String title, String description) {
}
