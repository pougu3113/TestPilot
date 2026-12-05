package com.testpilot.workflow;

import com.testpilot.dto.TestRunReport.CaseResult;

import java.util.List;
import java.util.UUID;

public record RunCheckpoint(UUID runId, String planFingerprint, String taskName, int totalCases,
                            Status status, List<CaseResult> results, List<Reflection> reflection,
                            RunEvaluation evaluation, String inFlightCase) {
    public enum Status { READY, RUNNING, PAUSED, COMPLETED, REVIEW_REQUIRED, INTERRUPTED }

    public static class Conflict extends IllegalStateException {
        public Conflict(String message) {
            super(message);
        }
    }

    RunCheckpoint transition(Status next, List<CaseResult> current, String inFlight) {
        var snapshot = List.copyOf(current);
        return new RunCheckpoint(runId, planFingerprint, taskName, totalCases, next, snapshot,
                Reflection.from(snapshot), RunEvaluation.from(totalCases, snapshot), inFlight);
    }
}
