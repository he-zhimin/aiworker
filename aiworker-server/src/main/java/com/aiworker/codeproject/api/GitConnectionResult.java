package com.aiworker.codeproject.api;

/** Result of a repository connectivity probe. Never carries credentials. */
public record GitConnectionResult(boolean ok, String message, Integer headCount) {
}
