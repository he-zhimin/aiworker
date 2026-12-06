package com.aiworker.cost.model;

public enum CostStatus {
    /** Amount was reported by the provider and is authoritative. */
    REPORTED,
    /** Amount was derived from a stored price version. */
    ESTIMATED,
    /** No price version covered the usage; the amount must stay null. */
    UNKNOWN
}
