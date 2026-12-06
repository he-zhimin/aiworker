package com.aiworker.workflow.artifact;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArtifactContractValidatorTest {

    private final ArtifactContractValidator validator =
            new ArtifactContractValidator(new ObjectMapper());

    @Test
    void acceptsJsonContainingRequiredFields() {
        ArtifactContract contract = new ArtifactContract(
                "json", List.of("summary", "score"), 64_000);

        ArtifactContractValidator.ValidationResult result =
                validator.validate("{\"summary\":\"ok\",\"score\":9}", contract);

        assertTrue(result.valid());
        assertNull(result.errorCode());
    }

    @Test
    void rejectsMissingRequiredField() {
        ArtifactContract contract = new ArtifactContract(
                "json", List.of("summary", "score"), 64_000);

        ArtifactContractValidator.ValidationResult result =
                validator.validate("{\"summary\":\"ok\"}", contract);

        assertFalse(result.valid());
        assertEquals("missing_field:score", result.errorCode());
    }

    @Test
    void rejectsInvalidJson() {
        ArtifactContract contract = new ArtifactContract(
                "json", List.of("summary"), 64_000);

        ArtifactContractValidator.ValidationResult result =
                validator.validate("not-json", contract);

        assertFalse(result.valid());
        assertEquals("invalid_json", result.errorCode());
    }

    @Test
    void rejectsOversizedArtifact() {
        ArtifactContract contract = new ArtifactContract("text", List.of(), 4);
        String content = "12345";

        ArtifactContractValidator.ValidationResult result = validator.validate(content, contract);

        assertFalse(result.valid());
        assertEquals("artifact_too_large", result.errorCode());
    }

    @Test
    void textContractAcceptsAnyTextWithinLimit() {
        ArtifactContract contract = new ArtifactContract("text", List.of(), 64);

        ArtifactContractValidator.ValidationResult result =
                validator.validate("plain text", contract);

        assertTrue(result.valid());
    }

    @Test
    void nullContractIsNoOp() {
        ArtifactContractValidator.ValidationResult result = validator.validate("anything", null);

        assertTrue(result.valid());
    }

    @Test
    void byteLimitUsesUtf8Bytes() {
        ArtifactContract contract = new ArtifactContract("text", List.of(), 2);
        String content = "中";

        ArtifactContractValidator.ValidationResult result = validator.validate(content, contract);

        assertFalse(result.valid());
        assertEquals(content.getBytes(StandardCharsets.UTF_8).length,
                contract.maxBytes() + 1);
    }
}
