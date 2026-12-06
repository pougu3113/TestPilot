package com.testpilot;

import com.sun.net.httpserver.HttpServer;
import com.testpilot.assertion.AssertionEngine;
import com.testpilot.agent.ExecutorAgent;
import com.testpilot.dto.ApiRequest;
import com.testpilot.dto.TestCase;
import com.testpilot.dto.TestPlan;
import com.testpilot.dto.TestRunReport.Outcome;
import com.testpilot.engine.HttpExecutor;
import com.testpilot.engine.RequestResolver;
import com.testpilot.openapi.OpenApiParser;
import com.testpilot.planner.Replanner;
import com.testpilot.planner.TestPlanner;
import com.testpilot.tools.ApiExecutionTools;
import com.testpilot.web.OpenApiTestController;
import com.testpilot.workflow.CheckpointStore;
import com.testpilot.workflow.TestWorkflow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.ai.dashscope.api-key=local-test-placeholder",
        "testpilot.knowledge.enabled=false",
        "testpilot.target.allowed-routes=GET /actuator/health"
})
class OpenApiWorkflowTest {
    @TempDir
    Path checkpointDirectory;
    @Autowired
    private OpenApiTestController controller;
    @Autowired
    private WebApplicationContext webContext;

    private static final String SPEC = """
            openapi: 3.0.3
            info: {title: Widget test, version: "1"}
            servers: [{url: "http://unused.invalid"}]
            paths:
              /widgets/{id}:
                parameters:
                  - name: id
                    in: path
                    required: true
                    schema: {type: string}
                get:
                  operationId: getWidget
                  parameters:
                    - name: label
                      in: query
                      schema: {type: string, maxLength: 5}
                  responses:
                    "200":
                      $ref: "#/components/responses/Widget"
                post:
                  operationId: createWidget
                  requestBody:
                    required: true
                    content:
                      application/json:
                        schema: {type: object, required: [name], properties: {name: {type: string, minLength: 2}}}
                  x-test-rules:
                    - ruleId: EMPTY_NAME
                      condition: {name: ""}
                      assertions:
                        - {type: JSON_EQUALS, jsonPath: "$.code", expectedValue: "12"}
                  responses:
                    "400":
                      description: Invalid widget
                      content:
                        application/json:
                          schema: {type: object, required: [code], properties: {code: {type: integer}}}
            components:
              responses:
                Widget:
                  description: Widget
                  content:
                    application/json:
                      schema:
                        $ref: "#/components/schemas/Widget"
              schemas:
                Widget:
                  type: object
                  required: [name]
                  properties:
                    name: {type: string, minLength: 2}
            """;

    @Test
    void plannerReadsContractAndExecutionUsesActualResponses() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicInteger hits = new AtomicInteger();
        server.createContext("/widgets", exchange -> {
            try (exchange) {
                hits.incrementAndGet();
                boolean post = exchange.getRequestMethod().equals("POST");
                String query = exchange.getRequestURI().getRawQuery();
                String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                int status;
                String body;
                if (post && request.equals("{\"name\":\"\"}")) {
                    status = 400;
                    body = "{\"code\":12}";
                } else if (exchange.getRequestURI().getPath().equals("/widgets/known") && "label=a%26b".equals(query)) {
                    status = 200;
                    body = "{\"name\":\"ok\"}";
                } else {
                    status = 200;
                    body = "{\"name\":42}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            var plan = new TestPlan("Widget smoke", List.of(get("A", "known", List.of()), negative("B"), get("C", "other",
                    List.of()), get("D", "known", List.of("C"))));
            var model = mock(ChatModel.class);
            when(model.getOptions()).thenReturn(ChatOptions.builder().build());
            var mapper = JsonMapper.shared();
            when(model.call(any(Prompt.class))).thenReturn(new ChatResponse(
                    List.of(new Generation(new AssistantMessage(mapper.writeValueAsString(plan))))));
            MockMvc mvc = mvc(server.getAddress().getPort(), model);

            var generated = mvc.perform(post("/api/test-plans").contentType("application/json").content(
                            mapper.writeValueAsString(new OpenApiTestController.PlanInput(SPEC, List.of(), "测试 Widget"))))
                    .andDo(result -> {
                        if (result.getResolvedException() != null) {
                            throw result.getResolvedException();
                        }
                    })
                    .andExpect(status().isOk()).andExpect(jsonPath("$.testCases.length()").value(4))
                    .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
            assertEquals(0, hits.get());
            verify(model).call(argThat((Prompt prompt) -> prompt.getContents().contains("maxLength")
                    && prompt.getContents().contains("#/components/schemas/Widget")));

            var approvedPlan = mapper.readValue(generated, TestPlan.class);
            mvc.perform(post("/api/test-plans/execute").contentType("application/json").content(
                            mapper.writeValueAsString(new OpenApiTestController.ExecuteInput(SPEC, approvedPlan))))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.cases[0].outcome").value("PASS"))
                    .andExpect(jsonPath("$.cases[1].outcome").value("PASS"))
                    .andExpect(jsonPath("$.cases[2].outcome").value("FAIL"))
                    .andExpect(jsonPath("$.cases[3].outcome").value("SKIPPED"));
            assertEquals(3, hits.get());
            verify(model, times(1)).call(any(Prompt.class));
            var stream = mvc.perform(post("/api/test-plans/runs/stream").contentType("application/json")
                            .accept("text/event-stream").content(mapper.writeValueAsString(
                                    new OpenApiTestController.RunInput(SPEC, approvedPlan, null, 1))))
                    .andExpect(request().asyncStarted()).andReturn();
            mvc.perform(asyncDispatch(stream)).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.allOf(
                            org.hamcrest.Matchers.containsString("event:stage"),
                            org.hamcrest.Matchers.containsString("event:checkpoint"),
                            org.hamcrest.Matchers.containsString("event:done"),
                            org.hamcrest.Matchers.containsString("evidence"),
                            org.hamcrest.Matchers.containsString("PAUSED"))));
            assertEquals(4, hits.get());
            mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/test-plans/runs"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(2));
        } finally {
            server.stop(0);
        }
    }

    @Test
    void reportsInvalidCasesWithoutRejectingThePlan() throws Exception {
        var apis = new OpenApiParser().registry(SPEC);
        var validator = resolver(8080);
        var invalidRule = new TestCase("bad", "Rule mismatch", "createWidget",
                new ApiRequest("createWidget", Map.of("id", "known"), null, null, "{\"name\":\"example\"}"),
                List.of("EMPTY_NAME"), "400", null);
        var cases = validator.prepare(apis, new TestPlan("Widget", List.of(
                get("A", "known", List.of()), invalidRule, get("B", "..", List.of()),
                get("C", "known", List.of("absent")))), ids());
        var http = mock(HttpExecutor.class);
        when(http.execute(any())).thenReturn(new com.testpilot.dto.HttpResult(
                200, "{\"name\":\"ok\"}", 1, "application/json"));
        var results = new ApiExecutionTools(http, new AssertionEngine()).execute("Widget", cases).cases();
        assertEquals(List.of("PASS", "ERROR", "ERROR", "SKIPPED"),
                results.stream().map(result -> result.outcome().name()).toList());
        verify(http).execute(any());
        assertThrows(IllegalArgumentException.class, () -> new OpenApiParser().registry(
                SPEC.replace("#/components/responses/Widget", "https://unused.invalid/schema.json")));
    }

    @Test
    void springWiresControllerAndAppliesConfiguredRoutes() {
        var unknownRoute = new OpenApiTestController.PlanInput(null, List.of("submitOrder"), "测试下单");
        assertThrows(IllegalArgumentException.class, () -> controller.plan(unknownRoute));
    }

    @Test
    void mcpAdvertisesReadOnlyWorkflowTools() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(webContext).build();
        mvc.perform(post("/mcp").contentType("application/json")
                        .accept("application/json", "text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18")
                        .content("""
                                {"jsonrpc":"2.0","id":1,"method":"tools/list","params":{}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.tools.length()").value(2));
        mvc.perform(post("/mcp").contentType("application/json")
                        .accept("application/json", "text/event-stream")
                        .header("MCP-Protocol-Version", "2025-06-18")
                        .content("""
                                {"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"list_testing_skills","arguments":{}}}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result.content[0].text").isNotEmpty());
    }

    @Test
    void supportsOpenApi31AndTheBundledSpecification() throws Exception {
        var parser = new OpenApiParser();
        var registry = parser.registry(new ClassPathResource("openapi.yaml").getContentAsString(StandardCharsets.UTF_8));
        assertEquals("/actuator/health", registry.getApi("getGatewayHealth").path());

        var apis = parser.registry(SPEC.replace("3.0.3", "3.1.0"));
        var prepared = resolver(8080).prepare(apis,
                new TestPlan("Widget", List.of(get("A", "known", List.of()))), ids());
        var http = mock(HttpExecutor.class);
        when(http.execute(any())).thenReturn(new com.testpilot.dto.HttpResult(
                200, "{\"name\":\"x\"}", 5, "application/json"));
        var outcome = new ApiExecutionTools(http, new AssertionEngine()).execute("Widget", prepared);
        assertEquals(Outcome.FAIL, outcome.cases().getFirst().outcome());
    }

    private MockMvc mvc(int port, ChatModel model) throws Exception {
        var resolver = resolver(port);
        var planner = new TestPlanner(ChatClient.builder(model));
        var checkpoints = new CheckpointStore(checkpointDirectory.toString());
        var agent = new ExecutorAgent(new ApiExecutionTools(new HttpExecutor(), new AssertionEngine()));
        var controller = new OpenApiTestController(new OpenApiParser(), planner,
                new TestWorkflow(agent, checkpoints), checkpoints,
                new Replanner(planner), resolver,
                new ClassPathResource("openapi.yaml"));
        return MockMvcBuilders.standaloneSetup(controller).build();
    }

    private static RequestResolver resolver(int port) {
        return new RequestResolver("http://127.0.0.1:" + port, "GET /widgets/{id}, POST /widgets/{id}", "");
    }

    private static java.util.Set<String> ids() {
        return java.util.Set.of("getWidget", "createWidget");
    }

    private static TestCase get(String id, String widget, List<String> dependencies) {
        return new TestCase(id, "Widget lookup", "getWidget",
                new ApiRequest("getWidget", Map.of("id", widget), Map.of("label", "a&b"), null, null),
                List.of(), "200", dependencies);
    }

    private static TestCase negative(String id) {
        return new TestCase(id, "Empty widget name", "createWidget",
                new ApiRequest("createWidget", Map.of("id", "known"), null,
                        Map.of("Content-Type", "text/plain"), "{\"name\":\"\"}"),
                List.of("EMPTY_NAME"), "400", null);
    }
}
