package com.testpilot.workflow;

import com.testpilot.agent.ExecutorAgent;
import com.testpilot.dto.TestPlan;
import com.testpilot.dto.TestRunReport.CaseResult;
import com.testpilot.dto.TestRunReport.Outcome;
import com.testpilot.engine.TaskContext;
import com.testpilot.engine.PreparedCase;
import org.springframework.stereotype.Component;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import static com.testpilot.workflow.RunCheckpoint.Status.*;

@Component
public class TestWorkflow {
    private enum Node { ROUTE, EXECUTE, CHECKPOINT, REFLECT, END }
    private static final long CONTEXT_TTL = Duration.ofMinutes(30).toNanos();

    private final ExecutorAgent executor;
    private final CheckpointStore checkpoints;
    private final ConcurrentHashMap<UUID, PausedContext> contexts = new ConcurrentHashMap<>();

    public TestWorkflow(ExecutorAgent executor, CheckpointStore checkpoints) {
        this.executor = executor;
        this.checkpoints = checkpoints;
    }

    public RunCheckpoint run(String document, TestPlan plan, List<PreparedCase> cases, UUID resumeId, Integer steps) {
        return run(document, plan, cases, resumeId, steps, checkpoint -> {});
    }

    public RunCheckpoint run(String document, TestPlan plan, List<PreparedCase> cases, UUID resumeId, Integer steps,
                             Consumer<RunCheckpoint> progress) {
        if (steps != null && (steps < 1 || steps > 20)) {
            throw new IllegalArgumentException("maxSteps 必须介于 1 和 20");
        }
        int budget = steps == null ? cases.size() : steps;
        UUID id = resumeId == null ? UUID.randomUUID() : resumeId;
        String fingerprint = fingerprint(document, plan);
        return checkpoints.exclusively(id, () -> {
            var checkpoint = resumeId == null
                    ? new RunCheckpoint(id, fingerprint, plan.taskName(), cases.size(), READY, List.of(), List.of(),
                            RunEvaluation.from(cases.size(), List.of()), null)
                    : checkpoints.load(id);
            if (!checkpoint.planFingerprint().equals(fingerprint)) {
                throw new IllegalArgumentException("恢复需要提交同一份 OpenAPI 文档和测试计划");
            }
            if (resumeId != null && checkpoint.status() != PAUSED) {
                throw new RunCheckpoint.Conflict(checkpoint.status() == RUNNING
                        ? "上次请求结果未知，检查目标状态后创建新的测试计划"
                        : "只有暂停的运行可以恢复");
            }
            long now = System.nanoTime();
            contexts.entrySet().removeIf(entry -> now - entry.getValue().storedAt() > CONTEXT_TTL);
            var paused = contexts.get(id);
            var context = paused == null ? new TaskContext() : paused.context();
            checkResumeBindings(cases, checkpoint.results(), context);
            if (resumeId == null) {
                checkpoints.save(checkpoint);
            }
            progress.accept(checkpoint);
            return traverse(checkpoint, cases, context, budget, progress);
        });
    }

    public RunCheckpoint verified(UUID id, String document, TestPlan plan) {
        var checkpoint = checkpoints.load(id);
        if (!checkpoint.planFingerprint().equals(fingerprint(document, plan))) {
            throw new IllegalArgumentException("必须提交与运行一致的 OpenAPI 文档和测试计划");
        }
        return checkpoint;
    }

    private RunCheckpoint traverse(RunCheckpoint checkpoint, List<PreparedCase> cases, TaskContext context, int budget,
                                   Consumer<RunCheckpoint> progress) {
        var results = new ArrayList<>(checkpoint.results());
        var baseline = results.size();
        var node = Node.ROUTE;
        while (node != Node.END) {
            node = switch (node) {
                case ROUTE -> results.size() == cases.size() || results.size() - baseline == budget
                        || Thread.currentThread().isInterrupted() ? Node.REFLECT : Node.EXECUTE;
                case EXECUTE -> {
                    var prepared = cases.get(results.size());
                    checkpoint = checkpoint.transition(RUNNING, results, prepared.testCase().caseId());
                    checkpoints.save(checkpoint);
                    progress.accept(checkpoint);
                    results.add(executor.execute(prepared, context, results));
                    yield Node.CHECKPOINT;
                }
                case CHECKPOINT -> {
                    checkpoint = checkpoint.transition(PAUSED, results, null);
                    checkpoints.save(checkpoint);
                    progress.accept(checkpoint);
                    yield Node.ROUTE;
                }
                case REFLECT -> {
                    var status = Thread.currentThread().isInterrupted() ? INTERRUPTED
                            : results.size() < cases.size() ? PAUSED
                            : results.stream().allMatch(result -> result.outcome() == Outcome.PASS)
                              ? COMPLETED : REVIEW_REQUIRED;
                    checkpoint = checkpoint.transition(status, results, null);
                    checkpoints.save(checkpoint);
                    if (status == PAUSED && contexts.size() < 256) {
                        contexts.put(checkpoint.runId(), new PausedContext(context, System.nanoTime()));
                    } else {
                        contexts.remove(checkpoint.runId());
                    }
                    yield Node.END;
                }
                case END -> Node.END;
            };
        }
        return checkpoint;
    }

    private static void checkResumeBindings(List<PreparedCase> cases, List<CaseResult> completed, TaskContext context) {
        var passed = completed.stream().filter(result -> result.outcome() == Outcome.PASS)
                .map(CaseResult::caseId).toList();
        var blocked = completed.stream().filter(result -> result.outcome() != Outcome.PASS)
                .map(CaseResult::caseId).toList();
        for (var pending : cases.subList(completed.size(), cases.size())) {
            if (pending.testCase().bindings() == null || pending.dependencies().stream().anyMatch(blocked::contains)) {
                continue;
            }
            for (var binding : pending.testCase().bindings()) {
                if (binding != null && passed.contains(binding.fromCase())
                        && !context.contains(binding.fromCase(), binding.variable())) {
                    throw new RunCheckpoint.Conflict("前置响应变量已过期，无法恢复此运行");
                }
            }
        }
    }

    private static String fingerprint(String document, TestPlan plan) {
        try {
            var hash = MessageDigest.getInstance("SHA-256");
            hash.update(document.getBytes(StandardCharsets.UTF_8));
            hash.update((byte) 0);
            byte[] bytes = JsonMapper.shared().writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
                    .writeValueAsBytes(plan);
            return HexFormat.of().formatHex(hash.digest(bytes));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }

    private record PausedContext(TaskContext context, long storedAt) {}
}
