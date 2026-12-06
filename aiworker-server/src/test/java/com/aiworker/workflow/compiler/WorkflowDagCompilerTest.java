package com.aiworker.workflow.compiler;

import com.aiworker.workflow.compiler.ir.EdgeKind;
import com.aiworker.workflow.compiler.ir.NodeKind;
import com.aiworker.workflow.compiler.ir.ReworkPolicy;
import com.aiworker.workflow.compiler.ir.WorkflowGraph;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WorkflowDagCompilerTest {
    private final WorkflowParser parser = new WorkflowParser(new ObjectMapper());
    private final WorkflowDagValidator dagValidator = new WorkflowDagValidator();

    @Test
    void parsesV2AndRejectsCyclesAndUnknownReferences() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"agentName":"agent-a"},
                  {"name":"b","mode":{"type":"script","command":"echo b"},"reworkPolicy":"targeted_fix"}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"b","to":"a","kind":"failure"}]}
                """);
        assertEquals(NodeKind.AGENT, graph.steps().get(0).nodeKind());
        assertEquals(NodeKind.SCRIPT, graph.steps().get(1).nodeKind());
        assertEquals(ReworkPolicy.TARGETED_FIX, graph.steps().get(1).reworkPolicy());
        assertTrue(dagValidator.validate(graph).stream().anyMatch(e -> e.code().equals("dag.cycle")));

        WorkflowGraph unknown = parser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"agent"}}],
                 "edges":[{"from":"missing","to":"a","kind":"success"}]}
                """);
        assertTrue(dagValidator.validate(unknown).stream().anyMatch(e -> e.code().equals("dag.edge_unknown_node")));
    }

    @Test
    void v1RejectsV2FieldsInsteadOfIgnoringThem() {
        assertThrows(WorkflowParseException.class, () -> parser.parse("""
                {"schemaVersion":"1.0","steps":[{"name":"a","mode":{"type":"sequential"}}],
                 "edges":[{"from":"a","to":"a","kind":"success"}]}
                """));
        assertThrows(WorkflowParseException.class, () -> parser.parse("""
                {"schemaVersion":"1.0","steps":[{"name":"a","nodeKind":"agent","mode":{"type":"sequential"}}]}
                """));
        assertThrows(WorkflowParseException.class, () -> parser.parse("""
                {"schemaVersion":"1.0","steps":[{"name":"a","reworkPolicy":"full_redo","mode":{"type":"sequential"}}]}
                """));
    }

    @Test
    void validatesNodePoliciesAndForwardReworkTargets() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"script","command":"sudo rm -rf /"}},
                  {"name":"b","mode":{"type":"team","teamId":0}},
                  {"name":"c","mode":{"type":"approval","approvalKind":"release","approverChannels":[]}},
                  {"name":"d","mode":{"type":"sop","sopCode":""}},
                  {"name":"e","agentName":"a","mode":{"type":"agent"},"rejectTo":"later","reworkPolicy":"full_redo","maxReworks":2},
                  {"name":"later","agentName":"a","mode":{"type":"agent"}}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"b","to":"c","kind":"success"},
                          {"from":"c","to":"d","kind":"success"},
                          {"from":"d","to":"e","kind":"success"},
                          {"from":"e","to":"later","kind":"success"}]}
                """);
        var codes = dagValidator.validate(graph).stream().map(CompileError::code).toList();
        assertTrue(codes.contains("dag.script_command_forbidden"));
        assertTrue(codes.contains("dag.team_id_invalid"));
        assertTrue(codes.contains("dag.approval_channels_required"));
        assertTrue(codes.contains("dag.sop_code_required"));
        assertFalse(codes.contains("step.reject_to_must_reference_earlier_step"));
    }

    @Test
    void compilerChecksConditionalEdgeSyntaxAndAcl() {
        String json = """
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"agentName":"agent-a"},
                  {"name":"b","mode":{"type":"team","teamId":7}},
                  {"name":"c","mode":{"type":"sop","sopCode":"release"}}],
                 "edges":[{"from":"a","to":"b","kind":"conditional","expression":"outputs.a.tier == 'x' and"},
                          {"from":"b","to":"c","kind":"success"}]}
                """;
        WorkflowGraph graph = parser.parse(json);
        WorkflowAclPort port = mock(WorkflowAclPort.class);
        when(port.agentExists(99L, "agent-a")).thenReturn(true);
        when(port.teamInWorkspace(99L, 7L)).thenReturn(false);
        when(port.sopInWorkspace(99L, "release")).thenReturn(true);
        var result = new WorkflowCompiler(parser, new WorkflowSchemaValidator(),
                new OutputContentTypeChecker(), new WorkflowAclValidator(), new PebbleSubsetEvaluator())
                .compile(json, new PublishContext(99L, 1L), port);
        assertFalse(result.ok());
        assertTrue(result.errors().stream().anyMatch(e -> e.code().equals("expression.parse_failed")));
        assertTrue(result.errors().stream().anyMatch(e -> e.code().equals("acl.team_not_resolvable")));
        assertFalse(result.errors().stream().anyMatch(e -> e.code().equals("acl.sop_not_resolvable")));
    }

    @Test
    void rejectsDuplicateEdgesAndFailureConditionalOverlap() {
        WorkflowGraph graph = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"agent"},"agentName":"a"},
                  {"name":"b","mode":{"type":"agent"},"agentName":"a"},
                  {"name":"c","mode":{"type":"agent"},"agentName":"a"}],
                 "edges":[{"from":"a","to":"b","kind":"success"},
                          {"from":"a","to":"b","kind":"success"},
                          {"from":"a","to":"c","kind":"failure"},
                          {"from":"a","to":"c","kind":"conditional","expression":"true"}]}
                """);
        var codes = dagValidator.validate(graph).stream().map(CompileError::code).toList();
        assertTrue(codes.contains("dag.duplicate_edge"));
        assertTrue(codes.contains("dag.failure_conditional_overlap"));
    }

    @Test
    void noEdgesAndUnreachableReworkTargetFailClosed() {
        WorkflowGraph noEdges = parser.parse("""
                {"schemaVersion":"2.0","steps":[{"name":"a","mode":{"type":"agent"},"agentName":"a"}]}
                """);
        assertTrue(dagValidator.validate(noEdges).stream().anyMatch(e -> e.code().equals("dag.no_edges")));

        WorkflowGraph unreachable = parser.parse("""
                {"schemaVersion":"2.0","steps":[
                  {"name":"a","mode":{"type":"approval","approvalKind":"release","approverChannels":["feishu"]},"rejectTo":"b","maxReworks":1},
                  {"name":"b","mode":{"type":"agent"},"agentName":"a"}],
                 "edges":[{"from":"a","to":"b","kind":"success"}]}
                """);
        assertTrue(dagValidator.validate(unreachable).stream().anyMatch(e -> e.code().equals("dag.reject_to_unreachable")));
    }
}
