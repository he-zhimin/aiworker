package com.aiworker.agent.delegation;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import com.aiworker.channel.web.ChatStreamTracker;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Stops the sub-agents spawned under a conversation when that conversation's
 * stream is stopped.
 *
 * <p>A delegated child runs in its own conversation with its own
 * {@code RunState}; stopping only the parent would leave orphaned children
 * running (and burning tokens) after the user pressed Stop. This component
 * wires a {@link ChatStreamTracker} stop hook that, on every applied stop,
 * interrupts the whole delegation subtree rooted at the stopped conversation
 * and requests a stop on each descendant's own conversation.
 *
 * <p>The hook is registered at post-construct rather than as a constructor
 * dependency because {@link ChatStreamTracker} lives below the delegation layer
 * and must not depend on it — the optional {@code Consumer} keeps the arrow
 * pointing one way (delegation → tracker).
 *
 * <p>Descendants are stopped with {@link ChatStreamTracker#requestStopNoCascade}
 * so the hook is not re-entered for each child (the tree is already walked
 * here); {@link SubagentRegistry#interrupt} additionally flips the record to
 * {@code interrupted}, which the persistence listener mirrors to the DB.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubagentStopCascade {

    private final SubagentRegistry registry;
    private final ChatStreamTracker streamTracker;

    @PostConstruct
    void wire() {
        streamTracker.setStopCascade(this::stopDescendants);
    }

    /**
     * Interrupt every sub-agent in the delegation subtree of
     * {@code stoppedConversationId} and request a stop on each child
     * conversation. Visible for testing.
     */
    void stopDescendants(String stoppedConversationId) {
        if (stoppedConversationId == null) {
            return;
        }
        // Union of "whole tree rooted here" (root conversation stopped) and
        // "direct children" (an intermediate conversation stopped). Dedupe by
        // subagent id so a record matched by both views is stopped once.
        Map<String, SubagentRegistry.SubagentRecord> targets = new LinkedHashMap<>();
        for (SubagentRegistry.SubagentRecord r : registry.snapshotTree(stoppedConversationId)) {
            targets.put(r.subagentId(), r);
        }
        for (SubagentRegistry.SubagentRecord r : registry.snapshot(stoppedConversationId)) {
            targets.put(r.subagentId(), r);
        }
        if (targets.isEmpty()) {
            return;
        }
        for (SubagentRegistry.SubagentRecord rec : targets.values()) {
            if ("running".equals(rec.status().get())) {
                registry.interrupt(rec.subagentId());
            }
            // Stop the child's own run so its graph aborts at the next node
            // boundary even when no Disposable was registered (sync delegation).
            streamTracker.requestStopNoCascade(rec.childConversationId());
        }
        log.info("[SubagentStopCascade] stopped {} sub-agent(s) under conversation {}",
                targets.size(), stoppedConversationId);
    }
}