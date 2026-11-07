package com.aiworker.common.dag;

/**
 * Shared, format-stable digest builder for "upstream dependencies" of a task or
 * plan step.
 *
 * <p>Both plan-execute steps ({@link com.aiworker.planning.model.SubPlanEntity}'s
 * {@code dependencies} / {@code output_artifacts}) and team-board tasks
 * ({@link com.aiworker.team.model.TeamTaskEntity}'s {@code blockedBy} / {@code result})
 * need to hand their executor a compact, model-readable digest of what its
 * prerequisites produced. Previously each system serialised that digest in its
 * own way (planning: {@code PlanningService#collectUpstreamArtifacts}, team:
 * {@code TeamDispatchService#appendPrerequisiteResults}) with different formats
 * and limits. This class centralises the serialization so both surfaces stay
 * in sync and future consumers get the same bounded shape.
 *
 * <p>The builder is stateless and side-effect free: callers feed resolved
 * upstream entries (position id, display title, status, artifact/result text)
 * and receive a bounded digest string. It does not know how the upstream list
 * is derived — SubPlan and TeamTask each keep their own storage and edge logic.
 */
public final class DependencyDigestBuilder {

    /** Per-entry artifact/result cap (characters). */
    public static final int MAX_ENTRY_CHARS = 800;

    /** Whole-section cap (number of entries rendered). Prevents a wide DAG from
     * blowing a downstream step's context window. */
    public static final int MAX_ENTRIES = 5;

    private DependencyDigestBuilder() {
    }

    /** A single upstream dependency's digestable facts. */
    public record UpstreamEntry(
            /** 1-based display position (step number / task number). */
            int position,
            /** Human title, e.g. step description or task subject. */
            String title,
            /** Status text, e.g. completed / cancelled. */
            String status,
            /** Structured artifact JSON or free-text result; may be null. */
            String payload) {

        /** True when the entry has something worth rendering. */
        public boolean hasContent() {
            return payload != null && !payload.isBlank();
        }

        /** Bounded payload for embedding. */
        public String boundedPayload() {
            if (payload == null || payload.isBlank()) {
                return "";
            }
            return payload.length() > MAX_ENTRY_CHARS
                    ? payload.substring(0, MAX_ENTRY_CHARS) + "…"
                    : payload;
        }
    }

    /**
     * Render a bounded, uniform digest of the given upstream entries.
     *
     * @param header  a header line appended verbatim when at least one entry
     *                has content (callers pass "依赖的上游步骤产物…" or the
     *                team-board equivalent)
     * @param entries upstream entries, already in display order
     * @return a non-null, possibly empty, digest string (empty when no entry
     *         has content)
     */
    public static String build(String header, java.util.List<UpstreamEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(256);
        int rendered = 0;
        boolean headerWritten = false;
        for (UpstreamEntry e : entries) {
            if (!e.hasContent()) {
                continue;
            }
            if (!headerWritten && header != null && !header.isBlank()) {
                sb.append(header).append('\n');
                headerWritten = true;
            }
            sb.append("· #").append(e.position());
            if (e.title() != null && !e.title().isBlank()) {
                sb.append(" \"").append(e.title()).append('"');
            }
            if (e.status() != null && !e.status().isBlank()) {
                sb.append(" [").append(e.status()).append(']');
            }
            sb.append(": ").append(e.boundedPayload()).append('\n');
            rendered++;
            if (rendered >= MAX_ENTRIES) {
                sb.append("…（更多上游产物省略）\n");
                break;
            }
        }
        return sb.toString();
    }
}