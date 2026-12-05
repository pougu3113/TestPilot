package com.testpilot.dto;

import java.util.List;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.testpilot.knowledge.KnowledgeIndex.Source;

public record TestPlan(String taskName, List<TestCase> testCases, List<String> warnings,
                       @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Source> knowledgeSources) {
    public TestPlan(String taskName, List<TestCase> testCases) {
        this(taskName, testCases, List.of(), null);
    }

    public TestPlan(String taskName, List<TestCase> testCases, List<String> warnings) {
        this(taskName, testCases, warnings, null);
    }
}
