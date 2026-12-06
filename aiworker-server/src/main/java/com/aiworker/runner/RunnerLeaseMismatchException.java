package com.aiworker.runner;

/**
 * Raised when a runner presents a lease that no longer owns the task —
 * typically an expired lease that was re-dispatched, or another runner that
 * claimed it first.
 */
public class RunnerLeaseMismatchException extends RuntimeException {

    public RunnerLeaseMismatchException(String message) {
        super(message);
    }
}
