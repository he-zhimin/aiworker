package com.aiworker.sop.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

/**
 * Directed transition between two SOP nodes.
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class SopEdge {

    @JsonAlias("source_node_id")
    private String from;

    @JsonAlias("next_node_id")
    private String to;

    /** Natural-language condition the model should satisfy before taking it. */
    private String condition;

    /** Higher priority wins when several edges are eligible. */
    private int priority;

    private String label;
}