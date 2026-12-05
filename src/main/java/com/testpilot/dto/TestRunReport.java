package com.testpilot.dto;

import java.util.List;

public record TestRunReport(String taskName, List<CaseResult> cases) {
    public enum Outcome { PASS, FAIL, ERROR, SKIPPED }

    public record Check(String source, String target, boolean passed, String detail) {}

    public record CaseResult(String caseId, String caseName, String operationId, Outcome outcome,
                             Integer httpStatus, Long durationMs, List<Check> checks, String error,
                             ExchangeEvidence evidence) {
        public CaseResult(String caseId, String caseName, String operationId, Outcome outcome,
                          Integer httpStatus, Long durationMs, List<Check> checks, String error) {
            this(caseId, caseName, operationId, outcome, httpStatus, durationMs, checks, error, null);
        }
    }
}
