package com.testpilot.dto;

import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.annotation.JsonInclude;

public record TestCase(String caseId, String caseName, String operationId, ApiRequest request,
                       List<String> businessRuleIds, String expectedResponse, List<String> dependsOn,
                       Map<String, Export> exports, List<Binding> bindings,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> knowledgeIds) {
    public TestCase(String caseId, String caseName, String operationId, ApiRequest request,
                    List<String> businessRuleIds, String expectedResponse, List<String> dependsOn) {
        this(caseId, caseName, operationId, request, businessRuleIds, expectedResponse, dependsOn, null, null, null);
    }

    public TestCase(String caseId, String caseName, String operationId, ApiRequest request,
                    List<String> businessRuleIds, String expectedResponse, List<String> dependsOn,
                    Map<String, Export> exports, List<Binding> bindings) {
        this(caseId, caseName, operationId, request, businessRuleIds, expectedResponse, dependsOn, exports, bindings, null);
    }

    public record Export(String pointer, boolean secret) {}
    public record Binding(String fromCase, String variable, Destination destination, String name) {}
    public enum Destination { PATH, QUERY, BODY, BEARER }
}
