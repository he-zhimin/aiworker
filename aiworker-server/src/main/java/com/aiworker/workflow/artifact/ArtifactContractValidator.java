package com.aiworker.workflow.artifact;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

@Component
public class ArtifactContractValidator {

    private final ObjectMapper objectMapper;

    public ArtifactContractValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public ValidationResult validate(String content, ArtifactContract contract) {
        if (contract == null) {
            return ValidationResult.ok();
        }
        if (content == null) {
            return ValidationResult.error("empty_content");
        }
        if (content.getBytes(StandardCharsets.UTF_8).length > contract.maxBytes()) {
            return ValidationResult.error("artifact_too_large");
        }
        if (!"json".equals(contract.contentType())) {
            return ValidationResult.ok();
        }
        try {
            JsonNode node = objectMapper.readTree(content);
            for (String field : contract.requiredFields()) {
                if (!node.hasNonNull(field)) {
                    return ValidationResult.error("missing_field:" + field);
                }
            }
            return ValidationResult.ok();
        } catch (Exception e) {
            return ValidationResult.error("invalid_json");
        }
    }

    public record ValidationResult(boolean valid, String errorCode) {
        public static ValidationResult ok() {
            return new ValidationResult(true, null);
        }

        public static ValidationResult error(String errorCode) {
            return new ValidationResult(false, errorCode);
        }
    }
}
