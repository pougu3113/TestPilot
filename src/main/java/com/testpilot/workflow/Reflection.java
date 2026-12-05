package com.testpilot.workflow;

import com.testpilot.dto.TestRunReport.CaseResult;
import com.testpilot.dto.TestRunReport.Outcome;

import java.util.List;

public record Reflection(String caseId, String operationId, Reason reason) {
    public enum Reason {
        DEPENDENCY_BLOCKED, REQUEST_RESOLUTION, NO_RESPONSE, EXECUTION_ERROR, CONTRACT, BUSINESS, CONTRACT_AND_BUSINESS
    }

    static List<Reflection> from(List<CaseResult> results) {
        return results.stream().filter(result -> result.outcome() != Outcome.PASS)
                .map(result -> new Reflection(result.caseId(), result.operationId(), classify(result))).toList();
    }

    private static Reason classify(CaseResult result) {
        if (result.outcome() == Outcome.SKIPPED) {
            return Reason.DEPENDENCY_BLOCKED;
        }
        if (result.outcome() == Outcome.ERROR) {
            if ("REQUEST_RESOLUTION".equals(result.error())) {
                return Reason.REQUEST_RESOLUTION;
            }
            return result.httpStatus() == null ? Reason.NO_RESPONSE : Reason.EXECUTION_ERROR;
        }
        boolean contract = result.checks().stream().anyMatch(check -> !check.passed() && "contract".equals(check.source()));
        boolean business = result.checks().stream().anyMatch(check -> !check.passed() && !"contract".equals(check.source()));
        return contract ? (business ? Reason.CONTRACT_AND_BUSINESS : Reason.CONTRACT) : Reason.BUSINESS;
    }
}
