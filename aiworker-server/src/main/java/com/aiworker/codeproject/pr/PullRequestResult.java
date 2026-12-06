package com.aiworker.codeproject.pr;

/**
 * 新建 PR/MR 的结果。{@code number} 是平台侧编号（GitLab iid / GitHub & Gitea 的 number），
 * {@code url} 是 web 链接；失败时 {@code error} 给出平台返回的可读信息。
 */
public record PullRequestResult(boolean success, int number, String url, String error, int statusCode) {

    public static PullRequestResult ok(int number, String url) {
        return new PullRequestResult(true, number, url, null, 200);
    }

    public static PullRequestResult failure(int statusCode, String error) {
        return new PullRequestResult(false, -1, "", error, statusCode);
    }
}
