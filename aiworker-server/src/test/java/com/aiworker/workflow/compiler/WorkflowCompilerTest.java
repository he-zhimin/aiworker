package com.aiworker.workflow.compiler;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkflowCompilerTest {

    private WorkflowParser parser;
    private WorkflowCompiler compiler;

    @BeforeEach
    void setUp() {
        parser = new WorkflowParser(new ObjectMapper());
        compiler = new WorkflowCompiler(
                parser,
                new WorkflowSchemaValidator(),
                new OutputContentTypeChecker(),
                new WorkflowAclValidator(),
                new PebbleSubsetEvaluator()
        );
    }

    @Test
    void allPhasesPassOnRealisticOnboardingFlow() {
        String json = """
                {
                  "schemaVersion": "1.0",
                  "inputs": [{"name":"customerData","type":"json"}],
                  "steps": [
                    {"name":"enrich","agentName":"data-analyst","promptTemplate":"Enrich strict JSON: {{ inputs.customerData }}","mode":{"type":"sequential"},"outputVar":"enriched","outputContentType":"json"},
                    {"name":"vip-route","agentName":"sales","promptTemplate":"VIP onboarding: {{ outputs.enriched }}","mode":{"type":"conditional","expression":"outputs.enriched.tier == 'enterprise'"}},
                    {"name":"notify-feishu","agentName":"messenger","mode":{"type":"fan_out"},"promptTemplate":"feishu: {{ outputs.enriched }}"},
                    {"name":"notify-email","agentName":"messenger","mode":{"type":"fan_out"},"promptTemplate":"email: {{ outputs.enriched }}"},
                    {"name":"wait-acks","mode":{"type":"collect"}},
                    {"name":"record","mode":{"type":"write_memory","employeeId":"42","file":"MEMORY.md","mergeStrategy":"append","content":"onboarded"}}
                  ]
                }
                """;
        WorkflowAclPort port = new WorkflowAclPort() {
            @Override public boolean agentExists(long ws, String name) { return Set.of("data-analyst","sales","messenger").contains(name); }
            @Override public boolean agentIdExists(long ws, long id) { return false; }
            @Override public boolean channelAllowed(long ws, String name) { return true; }
            @Override public boolean employeeInWorkspace(long ws, String e) { return "42".equals(e); }
        };
        // PublishContext is (workspaceId, publisherId): ws=99, publisher=1.
        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), port);
        assertTrue(result.ok(),
                "expected clean compile but got: " + result.errors());
    }

    @Test
    void allPhasesAccumulateErrorsInOneCompile() {
        // Multiple kinds of errors at once: bad mergeStrategy + collect-without-fan_out + unknown agent.
        String json = """
                {"steps":[
                  {"name":"bad","agentName":"missing","mode":{"type":"sequential"}},
                  {"name":"join","mode":{"type":"collect"}},
                  {"name":"w","mode":{"type":"write_memory","employeeId":"42","file":"M.md","mergeStrategy":"weird","content":"x"}}
                ]}
                """;
        WorkflowAclPort port = new WorkflowAclPort() {
            @Override public boolean agentExists(long ws, String name) { return false; }
            @Override public boolean agentIdExists(long ws, long id) { return false; }
            @Override public boolean channelAllowed(long ws, String name) { return false; }
            @Override public boolean employeeInWorkspace(long ws, String e) { return true; }
        };
        // PublishContext is (workspaceId, publisherId): ws=99, publisher=1.
        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), port);
        assertTrue(result.errors().stream().anyMatch(e -> "step.collect.no_preceding_fan_out".equals(e.code())));
        assertTrue(result.errors().stream().anyMatch(e -> "step.write_memory.merge_unknown".equals(e.code())));
        assertTrue(result.errors().stream().anyMatch(e -> "acl.agent_not_resolvable".equals(e.code())));
    }

    @Test
    void parsesRejectToAndArtifactContract() {
        String json = """
                {"steps":[
                  {"name":"draft","agentName":"writer","mode":{"type":"sequential"}},
                  {"name":"review","agentName":"reviewer","mode":{"type":"sequential"},
                   "rejectTo":"draft","maxAttempts":3,"maxReworks":2,
                   "artifactContract":{"contentType":"json","requiredFields":["verdict"],"maxBytes":65536}}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.ok(), "expected clean compile but got: " + result.errors());
        var review = result.graph().steps().get(1);
        assertEquals("draft", review.rejectTo());
        assertEquals(3, review.maxAttempts());
        assertEquals(2, review.maxReworks());
        assertEquals("json", review.artifactContract().contentType());
        assertEquals(List.of("verdict"), review.artifactContract().requiredFields());
        assertEquals(65_536L, review.artifactContract().maxBytes());
    }

    @Test
    void rejectsForwardRejectToReference() {
        String json = """
                {"steps":[
                  {"name":"draft","agentName":"writer","mode":{"type":"sequential"},"rejectTo":"review"},
                  {"name":"review","agentName":"reviewer","mode":{"type":"sequential"}}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.errors().stream().anyMatch(e ->
                "step.reject_to_must_reference_earlier_step".equals(e.code())));
    }

    @Test
    void rejectsSelfRejectToReference() {
        String json = """
                {"steps":[
                  {"name":"review","agentName":"reviewer","mode":{"type":"sequential"},"rejectTo":"review"}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.errors().stream().anyMatch(e ->
                "step.reject_to_self".equals(e.code())));
    }

    @Test
    void rejectsInvalidAttemptLimits() {
        String json = """
                {"steps":[
                  {"name":"draft","agentName":"writer","mode":{"type":"sequential"},"maxAttempts":0,"maxReworks":21}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.errors().stream().anyMatch(e ->
                "step.max_attempts_invalid".equals(e.code())));
        assertTrue(result.errors().stream().anyMatch(e ->
                "step.max_reworks_invalid".equals(e.code())));
    }

    @Test
    void rejectsInvalidArtifactContract() {
        String json = """
                {"steps":[
                  {"name":"draft","agentName":"writer","mode":{"type":"sequential"},
                   "artifactContract":{"contentType":"xml","requiredFields":[],"maxBytes":0}}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.errors().stream().anyMatch(e ->
                "step.artifact_content_type_unsupported".equals(e.code())));
        assertTrue(result.errors().stream().anyMatch(e ->
                "step.artifact_max_bytes_invalid".equals(e.code())));
    }

    @Test
    void requireOkThrowsWithAllErrors() {
        String json = """
                {"steps":[{"name":"a","mode":{"type":"sequential"}}]}
                """;
        WorkflowAclPort permissive = new WorkflowAclPort() {
            @Override public boolean agentExists(long ws, String name) { return true; }
            @Override public boolean agentIdExists(long ws, long id) { return true; }
            @Override public boolean channelAllowed(long ws, String name) { return true; }
            @Override public boolean employeeInWorkspace(long ws, String e) { return true; }
        };
        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), permissive);
        WorkflowCompileFailedException e = assertThrows(WorkflowCompileFailedException.class, result::requireOk);
        assertEquals(result.errors().size(), e.errors().size());
    }

    @Test
    void parsesFileArtifactSpecsAndInfersContentType() {
        String json = """
                {"steps":[
                  {"name":"build","agentName":"writer","mode":{"type":"sequential"},
                   "artifactContract":{"contentType":"text","requiredFields":[],"maxBytes":1024,
                     "files":[
                       {"path":"out/report.md"},
                       {"path":"out/data.json","contentType":"application/json","required":false}
                     ]}}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.ok(), "expected clean compile but got: " + result.errors());
        var files = result.graph().steps().get(0).artifactContract().files();
        assertEquals(2, files.size());
        assertEquals("out/report.md", files.get(0).path());
        assertEquals("text/markdown", files.get(0).contentType());
        assertTrue(files.get(0).required());
        assertEquals("application/json", files.get(1).contentType());
        assertEquals(false, files.get(1).required());
    }

    @Test
    void rejectsArtifactFilePathsThatEscapeWorkspace() {
        String json = """
                {"steps":[
                  {"name":"build","agentName":"writer","mode":{"type":"sequential"},
                   "artifactContract":{"contentType":"text","requiredFields":[],"maxBytes":1024,
                     "files":[{"path":"../secret.txt"}]}}
                ]}
                """;

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.errors().stream().anyMatch(e ->
                "step.artifact_path_invalid".equals(e.code())));
    }

    @Test
    void rejectsTooManyArtifactFiles() {
        StringBuilder files = new StringBuilder();
        for (int i = 0; i < 33; i++) {
            if (i > 0) files.append(',');
            files.append("{\"path\":\"out/f").append(i).append(".txt\"}");
        }
        String json = """
                {"steps":[
                  {"name":"build","agentName":"writer","mode":{"type":"sequential"},
                   "artifactContract":{"contentType":"text","requiredFields":[],"maxBytes":1024,
                     "files":[%s]}}
                ]}
                """.formatted(files);

        WorkflowCompiler.Result result = compiler.compile(json, new PublishContext(99L, 1L), null);

        assertTrue(result.errors().stream().anyMatch(e ->
                "step.artifact_files_too_many".equals(e.code())));
    }
}
