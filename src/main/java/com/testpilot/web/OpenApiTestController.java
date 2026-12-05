package com.testpilot.web;

import com.testpilot.dto.TestPlan;
import com.testpilot.dto.TestRunReport;
import com.testpilot.engine.RequestResolver;
import com.testpilot.openapi.ApiDefinition;
import com.testpilot.openapi.ApiRegistry;
import com.testpilot.openapi.OpenApiParser;
import com.testpilot.planner.PlanValidator;
import com.testpilot.planner.Replanner;
import com.testpilot.planner.TestPlanner;
import com.testpilot.planner.TestingSkill;
import com.testpilot.workflow.CheckpointStore;
import com.testpilot.workflow.RunCheckpoint;
import com.testpilot.workflow.TestWorkflow;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import org.springframework.http.MediaType;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.function.Consumer;

@RestController
@RequestMapping("/api/test-plans")
public class OpenApiTestController {
    private final OpenApiParser parser;
    private final TestPlanner planner;
    private final PlanValidator validator;
    private final TestWorkflow workflow;
    private final CheckpointStore checkpoints;
    private final Replanner replanner;
    private final RequestResolver resolver;
    private final String bundledDocument;

    public OpenApiTestController(OpenApiParser parser, TestPlanner planner, PlanValidator validator,
                                 TestWorkflow workflow, CheckpointStore checkpoints, Replanner replanner,
                                 RequestResolver resolver,
                                 @Value("classpath:openapi.yaml") Resource bundledDocument) throws IOException {
        this.parser = parser;
        this.planner = planner;
        this.validator = validator;
        this.workflow = workflow;
        this.checkpoints = checkpoints;
        this.replanner = replanner;
        this.resolver = resolver;
        this.bundledDocument = bundledDocument.getContentAsString(StandardCharsets.UTF_8);
    }

    @PostMapping
    public TestPlan plan(@RequestBody PlanInput input) {
        return plan(input, message -> {});
    }

    private TestPlan plan(PlanInput input, Consumer<String> progress) {
        ApiRegistry apis = registry(input.openApi());
        List<ApiDefinition> operations = operations(apis, input.operationIds());
        if (input.requirement() == null || input.requirement().isBlank() || input.requirement().length() > 6_000) {
            throw new IllegalArgumentException("请输入 1 至 6000 字符的测试需求");
        }
        if (input.projectId() != null) {
            KnowledgeController.validateProject(input.projectId());
        }
        try {
            TestPlan plan = planner.plan(apis, operations, input.requirement(), input.skill(), null, input.projectId(), progress);
            return validateDraft(apis, operations, plan);
        } catch (org.springframework.ai.retry.NonTransientAiException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "百炼拒绝了 Planner 的模型请求", error);
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "生成测试计划失败或计划未通过校验", error);
        }
    }

    @PostMapping("/execute")
    public TestRunReport execute(@RequestBody ExecuteInput input) {
        var run = run(new RunInput(input.openApi(), input.plan(), null, null));
        return new TestRunReport(run.taskName(), run.results());
    }

    @PostMapping("/runs")
    public RunCheckpoint run(@RequestBody RunInput input) {
        return run(input, checkpoint -> {});
    }

    private RunCheckpoint run(RunInput input, Consumer<RunCheckpoint> progress) {
        String document = document(input.openApi());
        ApiRegistry apis = parser.registry(document);
        var target = resolver.target(input.targetBaseUrl());
        var prepared = validator.prepare(apis, input.plan(), ids(operations(apis, null)), target);
        String identity = target.equals(resolver.target(null)) ? document : document + "\n" + target;
        return workflow.run(identity, input.plan(), prepared, input.resumeId(), input.maxSteps(), progress);
    }

    @PostMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter planStream(@RequestBody PlanInput input) {
        return WorkflowStream.start(stream -> {
            stream.send("stage", Map.of("stage", "PLANNING", "message", "读取接口契约并调用 Planner"));
            stream.send("plan", plan(input, message -> stream.send("stage", Map.of("stage", "RETRIEVAL", "message", message))));
        });
    }

    @PostMapping(value = "/runs/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter runStream(@RequestBody RunInput input) {
        return WorkflowStream.start(stream -> {
            stream.send("stage", Map.of("stage", "VALIDATING", "message", "校验测试计划与目标路由"));
            var result = run(input, checkpoint -> stream.send("checkpoint", checkpoint));
            stream.send("done", result);
        });
    }

    @GetMapping("/runs")
    public List<CheckpointStore.RecentRun> recentRuns() {
        return checkpoints.recent();
    }

    @PostMapping("/inspect")
    public ProjectInfo inspect(@RequestBody ProjectInput input) {
        var apis = registry(input.openApi());
        var target = resolver.target(input.targetBaseUrl());
        var operations = apis.listApis().stream().map(api -> new OperationInfo(api.operationId(),
                api.method(), api.path(), api.description(), resolver.isAllowed(api))).toList();
        return new ProjectInfo(apis.document().path("info").path("title").asText(),
                apis.document().path("openapi").asText(), target.toString(), resolver.targetOptions(), operations);
    }

    @GetMapping("/runs/{id}")
    public RunCheckpoint checkpoint(@PathVariable UUID id) {
        return checkpoints.load(id);
    }

    @GetMapping("/skills")
    public List<TestingSkill.Descriptor> skills() {
        return TestingSkill.catalog();
    }

    @PostMapping("/runs/{id}/replan")
    public TestPlan replan(@PathVariable UUID id, @RequestBody ReplanInput input) {
        String document = document(input.openApi());
        ApiRegistry apis = parser.registry(document);
        validator.prepare(apis, input.plan(), ids(operations(apis, null)));
        var checkpoint = workflow.verified(id, document, input.plan());
        var operationIds = input.plan().testCases().stream().map(testCase -> testCase.operationId()).distinct().toList();
        var scope = operations(apis, operationIds);
        TestPlan revision;
        try {
            revision = replanner.revise(apis, scope, checkpoint, input.requirement(), input.skill());
        } catch (IllegalArgumentException error) {
            throw error;
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "模型未能生成修订计划", error);
        }
        try {
            return validateDraft(apis, scope, revision);
        } catch (RuntimeException error) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "修订计划未通过校验", error);
        }
    }

    private TestPlan validateDraft(ApiRegistry apis, List<ApiDefinition> operations, TestPlan plan) {
        if (plan != null && plan.taskName() != null && !plan.taskName().isBlank()
                && plan.testCases() != null && plan.testCases().isEmpty()
                && plan.warnings() != null && plan.warnings().stream().anyMatch(warning ->
                        warning != null && !warning.isBlank())) {
            return plan;
        }
        validator.prepare(apis, plan, ids(operations));
        return plan;
    }

    private ApiRegistry registry(String document) {
        return parser.registry(document(document));
    }

    private String document(String supplied) {
        return supplied == null ? bundledDocument : supplied;
    }

    private List<ApiDefinition> operations(ApiRegistry apis, List<String> operationIds) {
        List<ApiDefinition> candidates = operationIds == null || operationIds.isEmpty() ? apis.listApis()
                : operationIds.stream().distinct().map(apis::getApi).toList();
        List<ApiDefinition> allowed = candidates.stream().filter(resolver::isAllowed).toList();
        if (allowed.isEmpty() || operationIds != null && !operationIds.isEmpty() && allowed.size() != candidates.size()) {
            throw new IllegalArgumentException("请选择 testpilot.target.allowed-routes 内已配置的接口");
        }
        return allowed;
    }

    private static Set<String> ids(List<ApiDefinition> operations) {
        return operations.stream().map(ApiDefinition::operationId).collect(Collectors.toUnmodifiableSet());
    }

    @ResponseStatus(HttpStatus.BAD_REQUEST)
    @ExceptionHandler({IllegalArgumentException.class, tools.jackson.core.JacksonException.class})
    Map<String, String> handleInvalidInput(RuntimeException error) {
        return Map.of("error", error instanceof IllegalArgumentException && error.getMessage() != null
                ? error.getMessage() : "请求中的 JSON 无效");
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(NoSuchElementException.class)
    Map<String, String> handleMissingRun(NoSuchElementException error) {
        return Map.of("error", error.getMessage());
    }

    @ResponseStatus(HttpStatus.CONFLICT)
    @ExceptionHandler(RunCheckpoint.Conflict.class)
    Map<String, String> handleRunConflict(RunCheckpoint.Conflict error) {
        return Map.of("error", error.getMessage());
    }

    public record PlanInput(String openApi, List<String> operationIds, String requirement,
                            TestingSkill skill, String projectId) {
        public PlanInput(String openApi, List<String> operationIds, String requirement) {
            this(openApi, operationIds, requirement, null, null);
        }
    }

    public record ExecuteInput(String openApi, TestPlan plan) {}
    public record RunInput(String openApi, TestPlan plan, UUID resumeId, Integer maxSteps, String targetBaseUrl) {
        public RunInput(String openApi, TestPlan plan, UUID resumeId, Integer maxSteps) {
            this(openApi, plan, resumeId, maxSteps, null);
        }
    }
    public record ReplanInput(String openApi, TestPlan plan, String requirement, TestingSkill skill) {}
    public record ProjectInput(String openApi, String targetBaseUrl) {}
    public record ProjectInfo(String title, String openApiVersion, String targetBaseUrl, List<String> targets,
                              List<OperationInfo> operations) {}
    public record OperationInfo(String operationId, String method, String path, String description, boolean allowed) {}
}
