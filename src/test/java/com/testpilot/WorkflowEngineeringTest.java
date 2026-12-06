package com.testpilot;

import com.testpilot.agent.ExecutorAgent;
import com.testpilot.assertion.AssertionEngine;
import com.testpilot.dto.ApiRequest;
import com.testpilot.dto.HttpResult;
import com.testpilot.dto.TestCase;
import com.testpilot.dto.TestPlan;
import com.testpilot.engine.HttpExecutor;
import com.testpilot.engine.RequestResolver;
import com.testpilot.openapi.OpenApiParser;
import com.testpilot.planner.Replanner;
import com.testpilot.planner.TestPlanner;
import com.testpilot.planner.TestingSkill;
import com.testpilot.tools.ApiExecutionTools;
import com.testpilot.workflow.CheckpointStore;
import com.testpilot.workflow.Reflection;
import com.testpilot.workflow.RunCheckpoint;
import com.testpilot.workflow.TestWorkflow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class WorkflowEngineeringTest {
    @TempDir Path directory;

    private static final String DOCUMENT = """
            openapi: 3.0.3
            info: {title: Fixture API, version: '1'}
            components:
              securitySchemes:
                fixtureAuth: {type: http, scheme: bearer}
            paths:
              /session:
                post:
                  operationId: signIn
                  responses:
                    '200':
                      description: fixture session
                      content:
                        application/json:
                          schema:
                            type: object
                            required: [accessToken, itemId]
                            properties:
                              accessToken: {type: string}
                              itemId: {type: integer}
              /items/{id}:
                get:
                  operationId: getItem
                  security: [{fixtureAuth: []}]
                  parameters:
                    - {in: path, name: id, required: true, schema: {type: integer}}
                  responses:
                    '200':
                      description: fixture item
                      content:
                        application/json:
                          schema: {type: object, required: [name], properties: {name: {type: string}}}
            """;

    @Test
    void capturesRuntimeValuesAndResumesWithoutReplayingPriorRequest() throws Exception {
        var apis = new OpenApiParser().registry(DOCUMENT);
        var plan = plan();
        var prepared = validator().prepare(apis, plan, Set.of("signIn", "getItem"));
        var store = new CheckpointStore(directory.toString());
        var http = mock(HttpExecutor.class);
        when(http.execute(any())).thenReturn(new HttpResult(200, """
                {"accessToken":"local.fixture.secret","itemId":42}
                """, 5, "application/json"), new HttpResult(200, "{\"name\":\"Widget\"}", 2, "application/json"));
        var graph = graph(http, store);

        var paused = graph.run(DOCUMENT, plan, prepared, null, 1);
        assertEquals(RunCheckpoint.Status.PAUSED, paused.status());
        assertEquals(1, store.load(paused.runId()).results().size());
        assertFalse(Files.readString(directory.resolve(paused.runId() + ".json")).contains("local.fixture.secret"));
        assertThrows(IllegalStateException.class, () -> graph(http, store)
                .run(DOCUMENT, plan, prepared, paused.runId(), 1));
        assertThrows(IllegalArgumentException.class, () -> graph.run(DOCUMENT + "\n", plan, prepared, paused.runId(), 1));

        var done = graph.run(DOCUMENT, plan, prepared, paused.runId(), 1);
        assertEquals(RunCheckpoint.Status.COMPLETED, done.status());
        assertEquals(2, done.evaluation().passed());
        assertEquals(2, done.evaluation().coveredOperations());
        verify(http).execute(argThat(request -> request.uri().getPath().equals("/items/42")
                && request.headers().firstValue("Authorization").orElse("").equals("Bearer local.fixture.secret")));
        verify(http, times(2)).execute(any());
        assertThrows(IllegalStateException.class, () -> graph.run(DOCUMENT, plan, prepared, done.runId(), 1));
    }

    @Test
    void reflectsContractFailureAndPassesOnlyClassificationsIntoReplanner() throws Exception {
        var apis = new OpenApiParser().registry(DOCUMENT);
        var plan = plan();
        var prepared = validator().prepare(apis, plan, Set.of("signIn", "getItem"));
        var http = mock(HttpExecutor.class);
        when(http.execute(any())).thenReturn(new HttpResult(200, "{\"unexpected\":\"response.secret\"}", 1, "application/json"));
        var store = new CheckpointStore(directory.toString());
        var failed = graph(http, store).run(DOCUMENT, plan, prepared, null, null);
        assertEquals(RunCheckpoint.Status.REVIEW_REQUIRED, failed.status());
        assertEquals(List.of(Reflection.Reason.CONTRACT, Reflection.Reason.DEPENDENCY_BLOCKED),
                failed.reflection().stream().map(Reflection::reason).toList());
        assertEquals(1, failed.evaluation().skipped());
        verify(http, times(1)).execute(any());

        var planner = mock(TestPlanner.class);
        when(planner.plan(eq(apis), anyList(), eq("复查失败用例"), eq(TestingSkill.WORKFLOW),
                argThat(evidence -> evidence.contains("DEPENDENCY_BLOCKED") && !evidence.contains("response.secret"))))
                .thenReturn(new TestPlan("revision", List.of(), List.of("检查前置契约")));
        assertEquals("revision", new Replanner(planner).revise(apis, apis.listApis(), failed,
                "复查失败用例", TestingSkill.WORKFLOW).taskName());
    }

    @Test
    void rejectsSecretBindingsToQueryWhenResolvingTheCase() {
        var api = new OpenApiParser().registry(DOCUMENT);
        var source = plan().testCases().getFirst();
        var tested = plan().testCases().getLast();
        var invalid = new TestCase(tested.caseId(), tested.caseName(), tested.operationId(), tested.request(),
                null, "200", tested.dependsOn(), null, List.of(
                        new TestCase.Binding("A", "token", TestCase.Destination.QUERY, "x")));
        var cases = validator().prepare(api, new TestPlan("invalid", List.of(source, invalid)), Set.of("signIn", "getItem"));
        assertThrows(IllegalArgumentException.class,
                () -> cases.getLast().resolve(new com.testpilot.engine.TaskContext()));
    }

    private TestPlan plan() {
        var source = new TestCase("A", "fixture session", "signIn", new ApiRequest("signIn", null, null, null, null),
                null, "200", List.of(), Map.of("token", new TestCase.Export("/accessToken", true),
                "item", new TestCase.Export("/itemId", false)), null);
        var consumer = new TestCase("B", "fixture lookup", "getItem", new ApiRequest("getItem", null, null, null, null),
                null, "200", List.of("A"), null, List.of(
                new TestCase.Binding("A", "item", TestCase.Destination.PATH, "id"),
                new TestCase.Binding("A", "token", TestCase.Destination.BEARER, null)));
        return new TestPlan("fixture workflow", List.of(source, consumer));
    }

    private RequestResolver validator() {
        return new RequestResolver("http://localhost:8080", "POST /session, GET /items/{id}", "");
    }

    private TestWorkflow graph(HttpExecutor http, CheckpointStore store) {
        return new TestWorkflow(new ExecutorAgent(new ApiExecutionTools(http, new AssertionEngine())), store);
    }
}
