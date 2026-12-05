package com.testpilot.agent;

import com.testpilot.dto.TestRunReport.CaseResult;
import com.testpilot.dto.TestRunReport.Outcome;
import com.testpilot.engine.TaskContext;
import com.testpilot.planner.PlanValidator.PreparedCase;
import com.testpilot.tools.ApiExecutionTools;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class ExecutorAgent {
    private final ApiExecutionTools tools;

    public ExecutorAgent(ApiExecutionTools tools) {
        this.tools = tools;
    }

    public CaseResult execute(PreparedCase prepared, TaskContext context, List<CaseResult> completed) {
        var testCase = prepared.testCase();
        boolean blocked = prepared.dependencies().stream().anyMatch(id -> completed.stream()
                .noneMatch(result -> result.caseId().equals(id) && result.outcome() == Outcome.PASS));
        if (blocked || Thread.currentThread().isInterrupted()) {
            return new CaseResult(testCase.caseId(), testCase.caseName(), testCase.operationId(),
                    Outcome.SKIPPED, null, null, List.of(), "依赖用例未通过或执行已中断");
        }
        return tools.executeCase(prepared, context);
    }
}
