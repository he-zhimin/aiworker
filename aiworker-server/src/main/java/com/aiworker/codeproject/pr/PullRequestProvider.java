package com.aiworker.codeproject.pr;

import com.aiworker.codeproject.model.CodeProjectEntity;

/**
 * PR/MR 托管平台适配接口。实现类只做 HTTP 调用，不拼接 shell 命令，
 * token 只出现在请求头里、不落日志。
 */
public interface PullRequestProvider {

    /** 平台标识：gitlab / github / gitea */
    String name();

    PullRequestResult create(CodeProjectEntity project, PullRequestSpec spec, String token);

    /** 查询已创建 PR/MR 的远端状态；网络或平台错误返回 {@link PullRequestStatus#failed}。 */
    PullRequestStatus status(CodeProjectEntity project, int number, String token);

    /** 审批通过后合并 PR/MR；默认不支持，具体平台可覆写。 */
    default PullRequestResult merge(CodeProjectEntity project, int number, String token) {
        return PullRequestResult.failure(501, name() + " provider does not support merge");
    }
}
