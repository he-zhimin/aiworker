package com.aiworker.wiki.okf.dto;

/**
 * One OKF bundle health issue.
 *
 * <p>{@code issueType} is one of: {@code missing_type}, {@code broken_link},
 * {@code orphan_concept}, {@code duplicate_title}, {@code missing_citation}.
 */
public record OkfLintIssue(
        String issueType,
        String conceptId,
        String slug,
        String title,
        String message
) {
}