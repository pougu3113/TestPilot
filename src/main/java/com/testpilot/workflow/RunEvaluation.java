package com.testpilot.workflow;

import com.testpilot.dto.TestRunReport.CaseResult;
import com.testpilot.dto.TestRunReport.Outcome;

import java.util.List;

public record RunEvaluation(int planned, int processed, long passed, long failed, long errors, long skipped,
                            long requestsWithResponse, long coveredOperations, long assertions, long failedAssertions) {
    static RunEvaluation from(int planned, List<CaseResult> results) {
        var responses = results.stream().filter(result -> result.httpStatus() != null).toList();
        var checks = results.stream().flatMap(result -> result.checks().stream()).toList();
        return new RunEvaluation(planned, results.size(), count(results, Outcome.PASS), count(results, Outcome.FAIL),
                count(results, Outcome.ERROR), count(results, Outcome.SKIPPED), responses.size(),
                responses.stream().map(CaseResult::operationId).distinct().count(),
                checks.size(), checks.stream().filter(check -> !check.passed()).count());
    }

    private static long count(List<CaseResult> results, Outcome outcome) {
        return results.stream().filter(result -> result.outcome() == outcome).count();
    }
}
