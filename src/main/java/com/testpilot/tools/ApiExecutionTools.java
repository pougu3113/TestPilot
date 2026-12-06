package com.testpilot.tools;

import com.testpilot.assertion.AssertionEngine;
import com.testpilot.assertion.AssertionStatus;
import com.testpilot.dto.TestRunReport;
import com.testpilot.dto.ExchangeEvidence;
import com.testpilot.dto.TestRunReport.CaseResult;
import com.testpilot.dto.TestRunReport.Check;
import com.testpilot.dto.TestRunReport.Outcome;
import com.testpilot.agent.ExecutorAgent;
import com.testpilot.engine.HttpExecutor;
import com.testpilot.engine.TaskContext;
import com.testpilot.engine.PreparedCase;
import com.testpilot.engine.PreparedCase.ExecutionInput;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

@Component
public class ApiExecutionTools {
    private final HttpExecutor httpExecutor;
    private final AssertionEngine assertionEngine;

    public ApiExecutionTools(HttpExecutor httpExecutor, AssertionEngine assertionEngine) {
        this.httpExecutor = httpExecutor;
        this.assertionEngine = assertionEngine;
    }

    public TestRunReport execute(String taskName, List<PreparedCase> plan) {
        var results = new ArrayList<CaseResult>();
        var context = new TaskContext();
        var agent = new ExecutorAgent(this);
        for (PreparedCase prepared : plan) {
            results.add(agent.execute(prepared, context, results));
        }
        return new TestRunReport(taskName, List.copyOf(results));
    }

    public CaseResult executeCase(PreparedCase prepared, TaskContext context) {
        var testCase = prepared.testCase();
        var checks = new ArrayList<Check>();
        Integer status = null;
        Long duration = null;
        ExecutionInput input;
        try {
            input = prepared.resolve(context);
        } catch (RuntimeException error) {
            return new CaseResult(testCase.caseId(), testCase.caseName(), testCase.operationId(), Outcome.ERROR,
                    null, null, List.of(new Check("request", "Request", false,
                            error instanceof IllegalArgumentException && error.getMessage() != null
                                    ? error.getMessage() : "请求或断言无法解析")),
                    "REQUEST_RESOLUTION");
        }
        var requestEvidence = ExchangeEvidence.request(input.request(), input.body());
        ExchangeEvidence.Response responseEvidence = null;
        try {
            var response = httpExecutor.execute(input.request());
            responseEvidence = ExchangeEvidence.response(response);
            status = response.statusCode();
            duration = response.durationMs();
            checks.addAll(input.contract().evaluate(response));
            boolean assertionError = false;
            for (var rule : input.rules()) {
                var report = assertionEngine.assertAll(response, rule.assertions());
                assertionError |= report.overallStatus() == AssertionStatus.ERROR;
                for (var result : report.results()) {
                    checks.add(new Check(rule.id(), result.target(), result.status() == AssertionStatus.PASS,
                            result.message()));
                }
            }
            Outcome outcome = assertionError ? Outcome.ERROR
                    : checks.stream().allMatch(Check::passed) ? Outcome.PASS : Outcome.FAIL;
            if (outcome == Outcome.PASS) {
                context.capture(testCase, response);
            }
            return new CaseResult(testCase.caseId(), testCase.caseName(), testCase.operationId(),
                    outcome, status, duration, List.copyOf(checks), null, new ExchangeEvidence(requestEvidence, responseEvidence));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return new CaseResult(testCase.caseId(), testCase.caseName(), testCase.operationId(), Outcome.ERROR,
                    status, duration, List.copyOf(checks), "执行已中断", new ExchangeEvidence(requestEvidence, responseEvidence));
        } catch (IOException | RuntimeException error) {
            return new CaseResult(testCase.caseId(), testCase.caseName(), testCase.operationId(), Outcome.ERROR,
                    status, duration, List.copyOf(checks), error.getClass().getSimpleName(),
                    new ExchangeEvidence(requestEvidence, responseEvidence));
        }
    }
}
