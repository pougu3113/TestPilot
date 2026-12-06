package com.testpilot.engine;

import com.testpilot.assertion.BusinessRuleRegistry;
import com.testpilot.assertion.ContractAssertionCompiler;
import com.testpilot.dto.TestCase;
import com.testpilot.openapi.ApiRegistry;

import java.net.URI;
import java.net.http.HttpRequest;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record PreparedCase(TestCase testCase, ApiRegistry apis, RequestResolver resolver,
                           BusinessRuleRegistry ruleRegistry, ContractAssertionCompiler contracts, URI target,
                           Set<String> selectedOperations, Map<String, TestCase> earlier) {
    public List<String> dependencies() {
        return testCase.dependsOn() == null ? List.of() : testCase.dependsOn();
    }

    public ExecutionInput resolve(TaskContext context) {
        if (testCase.caseId() == null || testCase.caseId().isBlank() || earlier.containsKey(testCase.caseId())) {
            throw new IllegalArgumentException("用例需要唯一的 caseId");
        }
        String operationId = testCase.operationId();
        if (operationId == null || !selectedOperations.contains(operationId) || testCase.request() == null
                || !operationId.equals(testCase.request().operationId())) {
            throw new IllegalArgumentException("用例和请求必须引用已选定的同一接口");
        }
        var api = apis.getApi(operationId);
        RequestBindings.validate(testCase, dependencies(), earlier);
        var bound = RequestBindings.apply(testCase, binding -> context.require(binding.fromCase(), binding.variable()));
        var actualCase = new TestCase(testCase.caseId(), testCase.caseName(), testCase.operationId(),
                bound.request(), testCase.businessRuleIds(), testCase.expectedResponse(), testCase.dependsOn());
        return new ExecutionInput(resolver.resolve(apis, api, bound.request(), bound.bearer(), target),
                ruleRegistry.select(api, actualCase), bound.request().body(),
                contracts.compile(api, testCase.expectedResponse()));
    }
    public record ExecutionInput(HttpRequest request, List<BusinessRuleRegistry.Rule> rules, String body,
                                 ContractAssertionCompiler.Contract contract) {}
}
