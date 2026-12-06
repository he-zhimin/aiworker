package com.aiworker.codeproject.pr;

/**
 * 已创建 PR/MR 的远端状态快照。
 *
 * <p>{@code state} 保留平台原始值（open/opened/closed/merged），
 * {@code merged} 是统一的合入判定，供交付跟踪与 mr 门禁使用。
 */
public record PullRequestStatus(String state, boolean merged, String mergeCommit,
                                String webUrl, String error) {

    public static PullRequestStatus ok(String state, boolean merged, String mergeCommit, String webUrl) {
        return new PullRequestStatus(state, merged, mergeCommit, webUrl, null);
    }

    public static PullRequestStatus failed(String error) {
        return new PullRequestStatus("unknown", false, null, null, error);
    }
}
