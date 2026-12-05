package com.testpilot.planner;

import com.testpilot.assertion.BusinessRuleRegistry;
import com.testpilot.assertion.ContractAssertionCompiler;
import com.testpilot.dto.TestCase;
import com.testpilot.dto.TestPlan;
import com.testpilot.engine.RequestBindings;
import com.testpilot.engine.RequestResolver;
import com.testpilot.engine.TaskContext;
import com.testpilot.openapi.ApiDefinition;
import com.testpilot.openapi.ApiRegistry;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.StringNode;

import java.net.http.HttpRequest;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

@Component
public class PlanValidator {
    public static final int MAX_CASES = 20;

    private final RequestResolver resolver;

    public PlanValidator(RequestResolver resolver) {
        this.resolver = resolver;
    }

    public List<PreparedCase> prepare(ApiRegistry apis, TestPlan plan, Set<String> selectedOperations) {
        return prepare(apis, plan, selectedOperations, resolver.target(null));
    }

    public List<PreparedCase> prepare(ApiRegistry apis, TestPlan plan, Set<String> selectedOperations, URI target) {
        if (plan == null || blank(plan.taskName()) || plan.testCases() == null
                || plan.testCases().isEmpty() || plan.testCases().size() > MAX_CASES) {
            throw new IllegalArgumentException("计划必须包含任务名和 1 至 " + MAX_CASES + " 条用例");
        }
        var rules = new BusinessRuleRegistry(apis);
        var contracts = new ContractAssertionCompiler(apis);
        var earlier = new HashMap<String, TestCase>();
        var prepared = new ArrayList<PreparedCase>();
        for (TestCase testCase : plan.testCases()) {
            if (testCase == null || blank(testCase.caseId()) || blank(testCase.caseName())
                    || blank(testCase.operationId()) || earlier.containsKey(testCase.caseId())) {
                throw new IllegalArgumentException("用例必须有唯一 caseId、名称及 operationId");
            }
            if (!selectedOperations.contains(testCase.operationId()) || testCase.request() == null
                    || !testCase.operationId().equals(testCase.request().operationId())) {
                throw new IllegalArgumentException("用例和请求必须引用已选定的同一接口");
            }
            var dependencies = testCase.dependsOn() == null ? List.<String>of() : testCase.dependsOn();
            if (!earlier.keySet().containsAll(dependencies)) {
                throw new IllegalArgumentException("dependsOn 只能引用计划中排在当前用例之前的用例");
            }
            RequestBindings.validate(testCase, dependencies, earlier);
            var api = apis.getApi(testCase.operationId());
            var placeholder = RequestBindings.apply(testCase, binding -> StringNode.valueOf("preview"));
            var request = resolver.resolve(apis, api, placeholder.request(), placeholder.bearer(), target);
            var contract = contracts.compile(api, testCase.expectedResponse());
            boolean dynamic = testCase.bindings() != null && !testCase.bindings().isEmpty();
            var businessRules = rules.select(api, testCase, !dynamic);
            prepared.add(new PreparedCase(testCase, request, contract, businessRules, List.copyOf(dependencies),
                    apis, api, resolver, rules, dynamic, target));
            earlier.put(testCase.caseId(), testCase);
        }
        return List.copyOf(prepared);
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record PreparedCase(TestCase testCase, HttpRequest request, ContractAssertionCompiler.Contract contract,
                               List<BusinessRuleRegistry.Rule> rules, List<String> dependencies,
                               ApiRegistry apis, ApiDefinition api, RequestResolver resolver,
                               BusinessRuleRegistry ruleRegistry, boolean dynamic, URI target) {
        public ExecutionInput resolve(TaskContext context) {
            if (!dynamic) {
                return new ExecutionInput(request, rules, testCase.request().body());
            }
            var bound = RequestBindings.apply(testCase, binding -> context.require(binding.fromCase(), binding.variable()));
            var actualCase = new TestCase(testCase.caseId(), testCase.caseName(), testCase.operationId(),
                    bound.request(), testCase.businessRuleIds(), testCase.expectedResponse(), testCase.dependsOn());
            return new ExecutionInput(resolver.resolve(apis, api, bound.request(), bound.bearer(), target),
                    ruleRegistry.select(api, actualCase), bound.request().body());
        }
    }

    public record ExecutionInput(HttpRequest request, List<BusinessRuleRegistry.Rule> rules, String body) {}
}
