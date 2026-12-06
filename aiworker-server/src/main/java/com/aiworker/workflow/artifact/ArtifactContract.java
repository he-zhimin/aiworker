package com.aiworker.workflow.artifact;

import java.util.List;

public record ArtifactContract(String contentType, List<String> requiredFields, long maxBytes,
                               List<ArtifactFileSpec> files) {

    public ArtifactContract(String contentType, List<String> requiredFields, long maxBytes) {
        this(contentType, requiredFields, maxBytes, List.of());
    }

    public ArtifactContract {
        requiredFields = requiredFields == null ? List.of() : List.copyOf(requiredFields);
        files = files == null ? List.of() : List.copyOf(files);
    }
}
